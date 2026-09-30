package com.bluewinglabs.sensorapp.ui.debug

import com.bluewinglabs.sensorapp.sensor.PressureReading

/**
 * Rolling time window of pressure readings backing the debug screen's live
 * chart: [add] appends the newest reading and evicts everything older than
 * [windowMs] behind it.
 */
class SampleWindow(private val windowMs: Long) {

    private val buffer = ArrayDeque<PressureReading>()

    val samples: List<PressureReading> get() = buffer.toList()

    fun add(reading: PressureReading) {
        buffer.addLast(reading)
        while (buffer.first().timestampMs < reading.timestampMs - windowMs) {
            buffer.removeFirst()
        }
    }
}
