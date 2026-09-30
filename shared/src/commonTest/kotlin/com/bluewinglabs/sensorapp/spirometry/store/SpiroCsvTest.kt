package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals

class SpiroCsvTest {
    private val samples = listOf(
        SpiroSample(1_000_000L, 1013.25),
        SpiroSample(21_000_000L, 1013.5),
    )

    @Test
    fun encodesHeaderAndRows() {
        val text = SpiroCsv.encode(samples)
        assertEquals(
            "timestamp_ns,pressure_hpa\n1000000,1013.25\n21000000,1013.5\n",
            text,
        )
    }

    @Test
    fun roundTrips() {
        assertEquals(samples, SpiroCsv.decode(SpiroCsv.encode(samples)))
    }

    @Test
    fun decodeIgnoresBlankLines() {
        assertEquals(samples, SpiroCsv.decode(SpiroCsv.encode(samples) + "\n\n"))
    }
}
