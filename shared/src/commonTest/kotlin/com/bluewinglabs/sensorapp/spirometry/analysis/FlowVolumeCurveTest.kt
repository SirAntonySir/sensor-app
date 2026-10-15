package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FlowVolumeCurveTest {
    private val inhaleL = 0.8
    private val blowStartS = 3.0

    /**
     * Guided-shaped blow: quiet, 1 s inhale to -[inhaleL] below baseline, 0.8 s hold,
     * then the ideal 4 L / 8 L/s blow starting FROM the inhaled level (as in the box).
     */
    private fun guidedSeries(mutate: (te: Double, v: Double) -> Double = { _, v -> v }) =
        SignalProcessing.toSeries(
            SyntheticManoeuvre.pressureTrace(leadInS = blowStartS, totalS = blowStartS + 8.0) { te, v ->
                val shaped = when {
                    te < -1.8 -> 0.0
                    te < -0.8 -> -inhaleL * (te + 1.8)
                    else -> v - inhaleL
                }
                mutate(te, shaped)
            },
            baselineHpa = 1000.0,
            kLPerHpa = 0.01,
        )

    private val window = (blowStartS - 0.5)..(blowStartS + 7.5)

    @Test
    fun windowedFvcIsMeasuredFromMaximalInhalation() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(guidedSeries(), window))
        // Baseline-referenced (v3) this read 4.0 - 0.8 = 3.2 L.
        assertEquals(4.0, m.fvcL, 0.05)
        assertEquals(blowStartS, m.timeZeroS, 0.15)
        assertTrue(m.bevL < 0.10, "rebased start should have tiny BEV, got ${m.bevL}")
    }

    @Test
    fun preWindowOverpressureDoesNotLeakIntoFvc() {
        // A start-gesture-like +5 L excursion long before the window.
        val series = guidedSeries { te, v -> if (te in -8.0..-6.0) v + 5.0 else v }
        val m = assertNotNull(
            ManoeuvreAnalyzer.analyze(series, window.start..window.endInclusive),
        )
        assertEquals(4.0, m.fvcL, 0.05)
    }

    @Test
    fun expiratoryLimbStartsAtZeroAndEndsAtFvc() {
        val c = assertNotNull(FlowVolumeCurveBuilder.build(guidedSeries(), window))
        assertEquals(0.0, c.expiratory.first().volumeL, 1e-9)
        assertEquals(c.metrics.fvcL, c.expiratory.last().volumeL, 1e-9)
        assertEquals(c.metrics.pefLs, c.expiratory.maxOf { it.flowLs }, 1e-9)
    }

    @Test
    fun expiratoryLimbStopsAtFvcWhenVolumeIsLostAfterwards() {
        // Re-inhalation (or box leak) after the blow, still inside the window.
        val series = guidedSeries { te, v -> if (te > 5.0) v - 1.5 * (te - 5.0) else v }
        val c = assertNotNull(FlowVolumeCurveBuilder.build(series, window))
        assertEquals(c.metrics.fvcL, c.expiratory.last().volumeL, 1e-9)
        // Folding back = volume falling below what was already exhaled.
        var maxSoFar = 0.0
        c.expiratory.forEach { p ->
            assertTrue(p.volumeL > maxSoFar - 0.01, "limb folds back at ${p.volumeL} L (max $maxSoFar)")
            maxSoFar = maxOf(maxSoFar, p.volumeL)
        }
    }

    @Test
    fun inspiratoryLimbCoversTheMaxInhale() {
        val c = assertNotNull(FlowVolumeCurveBuilder.build(guidedSeries(), window))
        assertTrue(c.inspiratory.isNotEmpty())
        // Runs from the pre-inhale level (+0.8 L in the rebased frame) down to the zero point.
        assertEquals(inhaleL, c.inspiratory.first().volumeL, 0.05)
        assertEquals(0.0, c.inspiratory.last().volumeL, 1e-9)
        // Inhale flow is 0.8 L/s; expiration-up convention puts it below the axis.
        assertEquals(-inhaleL, c.inspiratory.minOf { it.flowLs }, 0.1)
    }

    @Test
    fun inspiratoryLimbSurvivesZeroPointAtExhaleOnset() {
        // Hold drifts down slightly, so the volume minimum (zero point) is the
        // last sample before the steep blow. The smoothed flow just before it
        // already contains the rise — the walk back must step over the onset.
        val series = guidedSeries { te, v -> if (te in -0.8..0.0) v - 0.01 * (te + 0.8) else v }
        val c = assertNotNull(FlowVolumeCurveBuilder.build(series, window))
        val z = c.metrics.zeroIdx
        assertTrue(series.flowLs[z - 1] >= 0.05, "precondition: onset leaks into flow before zero point")
        assertTrue(c.inspiratory.isNotEmpty(), "inspiratory limb dropped")
        assertEquals(inhaleL, c.inspiratory.first().volumeL, 0.05)
        assertEquals(0.0, c.inspiratory.last().volumeL, 1e-9)
    }

    @Test
    fun markersMatchAnalyticBlow() {
        val c = assertNotNull(FlowVolumeCurveBuilder.build(guidedSeries(), window))
        val pef = assertNotNull(c.marker(FlowVolumeMarkerKind.PEF))
        assertEquals(c.metrics.pefLs, pef.flowLs, 1e-9)

        // Decay phase of the synthetic blow: flow = (FVC - V) / tau.
        val tau = (4.0 - 0.5 * 8.0 * 0.08) / 8.0
        listOf(
            FlowVolumeMarkerKind.MEF75 to 1.0,
            FlowVolumeMarkerKind.MEF50 to 2.0,
            FlowVolumeMarkerKind.MEF25 to 3.0,
        ).forEach { (kind, exhaledL) ->
            val mk = assertNotNull(c.marker(kind), "$kind missing")
            assertEquals(exhaledL, mk.volumeL, 0.02)
            val expected = (4.0 - exhaledL) / tau
            assertEquals(expected, mk.flowLs, expected * 0.1, "$kind flow")
        }

        val fev1 = assertNotNull(c.marker(FlowVolumeMarkerKind.FEV1))
        assertEquals(c.metrics.fev1L, fev1.volumeL, 1e-9)
    }

    @Test
    fun unboundedLabRecordingKeepsBaselineAndHasNoInspiratoryLimb() {
        val series = SignalProcessing.toSeries(SyntheticManoeuvre.pressureTrace(), 1000.0, 0.01)
        val c = assertNotNull(FlowVolumeCurveBuilder.build(series, null))
        assertEquals(0, c.metrics.zeroIdx)
        assertTrue(c.inspiratory.isEmpty())
        assertEquals(4.0, c.metrics.fvcL, 0.05)
    }

    @Test
    fun noBlowGivesNoCurve() {
        val quiet = SyntheticManoeuvre.pressureTrace(fvcL = 0.0001, pefLs = 0.001)
        val series = SignalProcessing.toSeries(quiet, 1000.0, 0.01)
        assertEquals(null, FlowVolumeCurveBuilder.build(series, null))
    }
}
