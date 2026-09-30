package com.bluewinglabs.sensorapp.spirometry.capture

/** One raw barometer sample. Spec §7: sensor-hub timestamp, no computation at capture time. */
data class SpiroSample(val timestampNs: Long, val pressureHpa: Double)

/** In-memory ring buffer for the capture layer (spec §7). ~16k samples ≈ 5.5 min at 50 Hz. */
class SpiroCaptureBuffer(private val capacity: Int = DEFAULT_CAPACITY) {
    private val buffer = ArrayDeque<SpiroSample>(capacity)
    val size: Int get() = buffer.size

    fun add(sample: SpiroSample) {
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(sample)
    }

    fun snapshot(): List<SpiroSample> = buffer.toList()
    fun clear() = buffer.clear()

    companion object { const val DEFAULT_CAPACITY = 16_384 }
}
