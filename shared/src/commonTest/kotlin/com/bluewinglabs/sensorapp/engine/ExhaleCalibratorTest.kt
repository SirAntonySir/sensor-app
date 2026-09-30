package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ExhaleCalibratorTest {

    private fun TestScope.calibrate(trace: TraceBuilder): CalibrationState =
        ExhaleCalibrator(detectorFor(trace), scope = this).run {
            start()
            advanceUntilIdle()
            state.value
        }

    @Test
    fun singleBlowSetsMaxExhaleToItsPeak() = runTest {
        val state = calibrate(TraceBuilder().hold(0.0, 1.0).hold(3.0, 1.0).hold(0.0, 1.0))
        assertEquals(3.0, assertIs<CalibrationState.Done>(state).calibration.maxExhaleHpa, 1e-9)
    }

    @Test
    fun peakIsTakenAcrossTheWholeBlow() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).ramp(4.0, 0.3).ramp(2.5, 1.0).ramp(0.0, 0.5).hold(0.0, 1.0)
        val state = calibrate(trace)
        assertEquals(4.0, assertIs<CalibrationState.Done>(state).calibration.maxExhaleHpa, 1e-9)
    }

    @Test
    fun onlyTheFirstBlowCounts() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).hold(2.0, 1.0).hold(0.0, 1.0).hold(6.0, 1.0).hold(0.0, 1.0)
        val state = calibrate(trace)
        assertEquals(2.0, assertIs<CalibrationState.Done>(state).calibration.maxExhaleHpa, 1e-9)
    }

    @Test
    fun feebleBlowIsFlooredSoTargetsStayReachableButMeaningful() = runTest {
        val state = calibrate(TraceBuilder().hold(0.0, 1.0).hold(0.8, 1.0).hold(0.0, 1.0))
        assertEquals(
            ExhaleCalibrator.MIN_MAX_EXHALE_HPA,
            assertIs<CalibrationState.Done>(state).calibration.maxExhaleHpa,
        )
    }

    @Test
    fun breathingBelowBlowThresholdIsNotABlow() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).hold(0.3, 2.0).hold(0.0, 10.0)
        assertIs<CalibrationState.NoBlow>(calibrate(trace))
    }

    @Test
    fun blowStillInProgressReportsLivePeak() = runTest {
        val state = calibrate(TraceBuilder().hold(0.0, 1.0).hold(2.5, 0.5))
        assertEquals(2.5, assertIs<CalibrationState.Blowing>(state).peakHpa, 1e-9)
    }
}
