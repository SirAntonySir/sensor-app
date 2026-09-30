package com.bluewinglabs.sensorapp.ui.debug

import com.bluewinglabs.sensorapp.sensor.PressureReading
import kotlin.test.Test
import kotlin.test.assertEquals

class SampleWindowTest {

    private fun reading(t: Long, p: Double = 1000.0) = PressureReading(pressure = p, timestampMs = t)

    @Test
    fun keepsReadingsInsideTheWindow() {
        val window = SampleWindow(windowMs = 1000)
        window.add(reading(0, 1000.0))
        window.add(reading(500, 1001.0))
        window.add(reading(1000, 1002.0))

        assertEquals(listOf(0L, 500L, 1000L), window.samples.map { it.timestampMs })
    }

    @Test
    fun dropsReadingsOlderThanWindowRelativeToNewest() {
        val window = SampleWindow(windowMs = 1000)
        window.add(reading(0))
        window.add(reading(600))
        window.add(reading(1600))

        assertEquals(listOf(600L, 1600L), window.samples.map { it.timestampMs })
    }

    @Test
    fun preservesPressureValuesInOrder() {
        val window = SampleWindow(windowMs = 5000)
        window.add(reading(1, 999.5))
        window.add(reading(2, 1000.5))

        assertEquals(listOf(999.5, 1000.5), window.samples.map { it.pressure })
    }
}
