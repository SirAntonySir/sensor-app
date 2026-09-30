package com.bluewinglabs.sensorapp.pipeline

import com.bluewinglabs.sensorapp.sensor.BarometerThresholds
import com.bluewinglabs.sensorapp.sensor.PressureReading
import com.bluewinglabs.sensorapp.sensor.SensorSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow

/** Replays a fixed pressure trace (hPa) at 50 Hz, starting at t = 0 ms. */
class ScriptedSensorSource(pressures: List<Double>) : SensorSource {
    private val readings = pressures.mapIndexed { i, p ->
        PressureReading(pressure = p, timestampMs = i * BarometerThresholds.READING_INTERVAL_MS)
    }

    override val pressureFlow: Flow<PressureReading> = readings.asFlow()

    override fun start() {}

    override fun stop() {}
}

/** Builds a 50 Hz pressure trace segment by segment. */
class TraceBuilder(private val baseline: Double = 1000.0) {
    private val samples = mutableListOf<Double>()

    /** Holds [offsetHpa] above the baseline for [seconds]. */
    fun hold(offsetHpa: Double, seconds: Double) = apply {
        repeat(count(seconds)) { samples += baseline + offsetHpa }
    }

    /** Linear ramp from the last offset to [toOffsetHpa] over [seconds]. */
    fun ramp(toOffsetHpa: Double, seconds: Double) = apply {
        val from = (samples.lastOrNull() ?: baseline) - baseline
        val n = count(seconds)
        for (i in 1..n) samples += baseline + from + (toOffsetHpa - from) * i / n
    }

    fun build(): List<Double> = samples.toList()

    private fun count(seconds: Double) = (seconds * 1000 / BarometerThresholds.READING_INTERVAL_MS).toInt()
}
