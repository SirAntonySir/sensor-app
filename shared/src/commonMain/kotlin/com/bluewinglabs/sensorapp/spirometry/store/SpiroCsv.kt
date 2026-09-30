package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

object SpiroCsv {
    const val HEADER = "timestamp_ns,pressure_hpa"

    fun encode(samples: List<SpiroSample>): String = buildString {
        append(HEADER).append('\n')
        samples.forEach { append(it.timestampNs).append(',').append(it.pressureHpa).append('\n') }
    }

    fun decode(text: String): List<SpiroSample> =
        text.lineSequence()
            .drop(1)
            .filter { it.isNotBlank() }
            .map { line ->
                val comma = line.indexOf(',')
                SpiroSample(
                    timestampNs = line.substring(0, comma).trim().toLong(),
                    pressureHpa = line.substring(comma + 1).trim().toDouble(),
                )
            }
            .toList()
}
