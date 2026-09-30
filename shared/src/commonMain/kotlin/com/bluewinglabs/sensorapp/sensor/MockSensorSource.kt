package com.bluewinglabs.sensorapp.sensor

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import com.bluewinglabs.sensorapp.util.currentTimeMillis
import kotlin.math.PI
import kotlin.math.sin

/**
 * Mock sensor source for testing and emulator development.
 * Emits a sine wave pressure pattern simulating breathing.
 */
class MockSensorSource(
    private val baselinePressure: Double = 1013.25,
    private val amplitude: Double = 0.3,
    private val breathCycleMs: Long = 4000,
) : SensorSource {

    private var running = false
    private val timeMark = kotlin.time.TimeSource.Monotonic.markNow()

    override val pressureFlow: Flow<PressureReading> = flow {
        val startTime = currentTimeMillis()
        while (running) {
            val elapsed = currentTimeMillis() - startTime
            val phase = (elapsed % breathCycleMs).toDouble() / breathCycleMs
            val pressure = baselinePressure + amplitude * sin(2 * PI * phase)
            emit(PressureReading(
                pressure = pressure,
                timestampMs = currentTimeMillis(),
                timestampNs = timeMark.elapsedNow().inWholeNanoseconds,
            ))
            delay(BarometerThresholds.READING_INTERVAL_MS)
        }
    }

    override fun start() { running = true }
    override fun stop() { running = false }
}
