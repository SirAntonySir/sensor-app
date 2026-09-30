package com.bluewinglabs.sensorapp.pipeline

import com.bluewinglabs.sensorapp.sensor.BarometerThresholds
import com.bluewinglabs.sensorapp.sensor.PressureReading
import com.bluewinglabs.sensorapp.sensor.SensorSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.math.exp

/**
 * Processes raw pressure readings into breath events.
 * Ported from breathingapp-main/src/components/screens/Exercise/barometerService.tsx
 *
 * The rest-pressure baseline starts at the first reading and then follows
 * ambient drift (weather, HVAC, altitude): it low-pass-tracks the pressure
 * only while the signal is [BreathEvent.Idle], so a breath is never absorbed
 * into it. An offset that stays outside the tolerance for longer than any
 * breath ([STUCK_REZERO_MS]) is a step change, not a breath, and is re-zeroed.
 */
class BreathDetector(private val sensorSource: SensorSource) {

    private var baselinePressure: Double? = null
    private var lastTimestampMs: Long? = null
    private var activeSinceMs: Long? = null

    val breathFlow: Flow<BreathEvent> = sensorSource.pressureFlow.map { reading -> process(reading) }

    fun resetBaseline() {
        baselinePressure = null
        lastTimestampMs = null
        activeSinceMs = null
    }

    private fun process(reading: PressureReading): BreathEvent {
        val now = reading.timestampMs
        val dtMs = (now - (lastTimestampMs ?: now)).coerceAtLeast(0)
        lastTimestampMs = now

        var baseline = baselinePressure ?: reading.pressure
        var delta = reading.pressure - baseline

        if (abs(delta) <= BarometerThresholds.MINIMUM_TOLERANCE) {
            activeSinceMs = null
            baseline += (1 - exp(-dtMs.toDouble() / BASELINE_TAU_MS)) * delta
        } else {
            val since = activeSinceMs ?: now.also { activeSinceMs = it }
            if (now - since > STUCK_REZERO_MS) {
                baseline = reading.pressure
                delta = 0.0
                activeSinceMs = null
            }
        }
        baselinePressure = baseline

        val velocity = calculateVelocity(delta)
        return when {
            delta > BarometerThresholds.MINIMUM_TOLERANCE -> BreathEvent.Exhale(velocity, reading, delta)
            delta < -BarometerThresholds.MINIMUM_TOLERANCE -> BreathEvent.Inhale(velocity, reading, -delta)
            else -> BreathEvent.Idle(reading)
        }
    }

    companion object {
        /** Time constant of the idle baseline tracker. Drift lag ≈ drift rate × tau. */
        const val BASELINE_TAU_MS = 2_000.0

        /** Longer than any real breath: a deviation this persistent is the new rest. */
        const val STUCK_REZERO_MS = 20_000L

        /** velocity = sqrt(2 * pressureDelta_hPa * 100) -- from original app */
        fun calculateVelocity(pressureDeltaHpa: Double): Double {
            val absDelta = kotlin.math.abs(pressureDeltaHpa)
            return kotlin.math.sqrt(2.0 * absDelta * 100.0)
        }

        /** Trapezoidal integration of velocity over time */
        fun trapezoidalIntegral(y: List<Double>, x: List<Double>): Double {
            require(y.size == x.size) { "y and x must have the same length" }
            var integral = 0.0
            for (i in 0 until y.size - 1) {
                integral += (x[i + 1] - x[i]) * (y[i + 1] + y[i]) / 2.0
            }
            return integral
        }
    }
}

sealed class BreathEvent {
    abstract val reading: PressureReading

    /** [deltaHpa]: under-pressure below the rest baseline, as a positive magnitude. */
    data class Inhale(val velocity: Double, override val reading: PressureReading, val deltaHpa: Double) :
        BreathEvent()

    /** [deltaHpa]: over-pressure above the rest baseline. */
    data class Exhale(val velocity: Double, override val reading: PressureReading, val deltaHpa: Double) :
        BreathEvent()

    data class Idle(override val reading: PressureReading) : BreathEvent()
}
