package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.math.exp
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
    private fun guidedSeries(
        forcedInhale: Boolean = false,
        mutate: (te: Double, v: Double) -> Double = { _, v -> v },
    ) = SignalProcessing.toSeries(
        SyntheticManoeuvre.pressureTrace(
            leadInS = blowStartS,
            totalS = blowStartS + if (forcedInhale) 11.0 else 8.0,
        ) { te, v ->
            val shaped = when {
                te < -1.8 -> 0.0
                te < -0.8 -> -inhaleL * (te + 1.8)
                // Forced inspiration RV -> TLC: back to the max-inhale level (tau 0.4 s).
                forcedInhale && te >= 8.0 -> -inhaleL + v * exp(-(te - 8.0) / 0.4)
                else -> v - inhaleL
            }
            mutate(te, shaped)
        },
        baselineHpa = 1000.0,
        kLPerHpaS = 0.01,
    )

    private val window = (blowStartS - 0.5)..(blowStartS + 7.5)
    private val inhaleWindow = (blowStartS + 7.5)..(blowStartS + 11.0)

    @Test
    fun forcedInhaleClosesTheLoop() {
        val c = assertNotNull(FlowVolumeCurveBuilder.build(guidedSeries(forcedInhale = true), window, inhaleWindow))
        assertTrue(c.inspiratory.isNotEmpty())
        // Starts where expiration ended (RV) and returns to TLC (exhaled volume 0).
        assertEquals(c.expiratory.last().volumeL, c.inspiratory.first().volumeL, 1e-9)
        assertEquals(0.0, c.inspiratory.last().volumeL, 0.05)
        assertTrue(c.inspiratory.all { it.flowLs < 0.2 }, "inspiration must stay below the axis")
        assertEquals(c.metrics.fvcL, assertNotNull(c.fivcL), 0.05)
        // Analytic PIF = 4 L / 0.4 s = 10 L/s; smoothing shaves the spike.
        assertTrue(assertNotNull(c.pifLs) in 7.0..10.5, "PIF ${c.pifLs}")
    }

    @Test
    fun withoutForcedInhaleWindowOnlyExpirationIsPlotted() {
        // Even with the inhale in the data: legacy recordings have no window, and the
        // max inhale before the blow is never plotted (it would mislead on the loop axis).
        val c = assertNotNull(FlowVolumeCurveBuilder.build(guidedSeries(forcedInhale = true), window))
        assertTrue(c.inspiratory.isEmpty())
        assertEquals(null, c.fivcL)
        assertEquals(null, c.pifLs)
        assertEquals(c.metrics.fvcL, c.expiratory.last().volumeL, 1e-9)
    }

    @Test
    fun windowedFvcIsMeasuredFromMaximalInhalation() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(guidedSeries(), window))
        // Baseline-referenced (v3) this read 4.0 - 0.8 = 3.2 L.
        assertEquals(4.0, m.fvcL, 0.05)
        assertEquals(blowStartS, m.timeZeroS, 0.15)
        assertTrue(m.bevL < 0.10, "rebased start should have tiny BEV, got ${m.bevL}")
    }

    @Test
    fun zeroPointIsTheLastInhaleBeforeTheBlow() {
        // Double manoeuvre (field 2026-09-29, session 6): a short exhale of 1 L, a partial
        // re-inhale to 0.3 L above the first max inhale, and only then the forced blow.
        val series = guidedSeries { te, v ->
            when {
                te <= 0.0 -> v
                te < 1.0 -> -inhaleL + te * 1.0
                te < 2.0 -> -inhaleL + 1.0 - (te - 1.0) * 0.7
                else -> -inhaleL + 0.3 + SyntheticManoeuvre.volumeAt(te - 2.0, 4.0, 8.0, 0.08)
            }
        }
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series, window))
        // Measured from the first start this read 4.3 L.
        assertEquals(4.0, m.fvcL, 0.05)
        assertEquals(blowStartS + 2.0, m.timeZeroS, 0.15)
        assertTrue(m.bevL < 0.10, "BEV ${'$'}{m.bevL}")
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
    fun expiratoryLimbStartsAtZeroFlowWhenZeroPointSitsAtOnset() {
        // Hold drifts down slightly, so the volume minimum (zero point) is the last
        // sample before the steep blow; the smoothed flow there already carries the rise.
        val series = guidedSeries { te, v -> if (te in -0.8..0.0) v - 0.01 * (te + 0.8) else v }
        val c = assertNotNull(FlowVolumeCurveBuilder.build(series, window))
        assertTrue(series.flowLs[c.metrics.zeroIdx] > 0.05, "precondition: onset smear at the zero point")
        val first = c.expiratory.first()
        assertEquals(0.0, first.flowLs, 0.05)
        assertEquals(0.0, first.volumeL, 1e-9)
        assertTrue(c.expiratory.all { it.volumeL >= 0.0 }, "nothing beyond TLC")
    }

    @Test
    fun mefMarkersLieOnTheCurveWhenPefComesLate() {
        // Hesitant blow: 1 L at 1 L/s first, then the forced 3 L blow -> PEF after 25 % exhaled.
        val series = guidedSeries { te, v ->
            when {
                te <= 0.0 -> v
                te < 1.0 -> te * 1.0 - inhaleL
                else -> 1.0 + SyntheticManoeuvre.volumeAt(te - 1.0, 3.0, 8.0, 0.08) - inhaleL
            }
        }
        val c = assertNotNull(FlowVolumeCurveBuilder.build(series, window))
        listOf(FlowVolumeMarkerKind.MEF75, FlowVolumeMarkerKind.MEF50, FlowVolumeMarkerKind.MEF25).forEach { kind ->
            val mk = assertNotNull(c.marker(kind))
            val i = c.expiratory.indexOfFirst { it.volumeL >= mk.volumeL }
            val a = c.expiratory[i - 1]
            val b = c.expiratory[i]
            val onCurve = a.flowLs + (mk.volumeL - a.volumeL) / (b.volumeL - a.volumeL) * (b.flowLs - a.flowLs)
            assertEquals(onCurve, mk.flowLs, 1e-6, "\$kind off the curve")
        }
        // MEF75 sits on the slow 1 L/s lead-in, far below PEF.
        assertTrue(c.marker(FlowVolumeMarkerKind.MEF75)!!.flowLs < 3.0)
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
