package com.bluewinglabs.sensorapp.spirometry.capture

import kotlin.test.Test
import kotlin.test.assertEquals

class SpiroCaptureBufferTest {
    @Test
    fun keepsInsertionOrder() {
        val buf = SpiroCaptureBuffer(capacity = 4)
        (1..3).forEach { buf.add(SpiroSample(it.toLong(), 1000.0 + it)) }
        assertEquals(listOf(1L, 2L, 3L), buf.snapshot().map { it.timestampNs })
    }

    @Test
    fun dropsOldestWhenFull() {
        val buf = SpiroCaptureBuffer(capacity = 3)
        (1..5).forEach { buf.add(SpiroSample(it.toLong(), 1000.0)) }
        assertEquals(listOf(3L, 4L, 5L), buf.snapshot().map { it.timestampNs })
        assertEquals(3, buf.size)
    }

    @Test
    fun clearEmpties() {
        val buf = SpiroCaptureBuffer(capacity = 3)
        buf.add(SpiroSample(1L, 1000.0))
        buf.clear()
        assertEquals(0, buf.size)
    }
}
