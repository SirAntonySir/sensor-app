package com.cloudhaus.sensorapp.spirometry.analysis

import com.cloudhaus.sensorapp.spirometry.capture.SpiroSample

const val SPIRO_ANALYSIS_VERSION = 1
const val DEFAULT_K_L_PER_HPA = 0.01

class FlowVolumeSeries(val timeS: DoubleArray, val volumeL: DoubleArray, val flowLs: DoubleArray)

object SignalProcessing {
    fun baseline(samples: List<SpiroSample>, windowCount: Int = 50): Double =
        samples.take(windowCount).map { it.pressureHpa }.average()

    fun movingAverage(values: DoubleArray, window: Int): DoubleArray {
        if (window <= 1) return values.copyOf()
        val half = window / 2
        return DoubleArray(values.size) { i ->
            var sum = 0.0
            var n = 0
            for (j in (i - half)..(i + half)) {
                if (j in values.indices) { sum += values[j]; n++ }
            }
            sum / n
        }
    }

    fun toSeries(
        samples: List<SpiroSample>,
        baselineHpa: Double,
        kLPerHpa: Double = DEFAULT_K_L_PER_HPA,
        smoothWindow: Int = 5,
    ): FlowVolumeSeries {
        require(samples.size >= 2) { "need at least 2 samples" }
        val t0 = samples.first().timestampNs
        val t = DoubleArray(samples.size) { (samples[it].timestampNs - t0) / 1e9 }
        val v = DoubleArray(samples.size) { (samples[it].pressureHpa - baselineHpa) * kLPerHpa }
        val flow = DoubleArray(samples.size) { i ->
            when (i) {
                0 -> 0.0
                samples.lastIndex -> (v[i] - v[i - 1]) / (t[i] - t[i - 1])
                else -> (v[i + 1] - v[i - 1]) / (t[i + 1] - t[i - 1])
            }
        }
        return FlowVolumeSeries(t, v, movingAverage(flow, smoothWindow))
    }
}

data class SamplingStats(
    val count: Int,
    val meanHz: Double,
    val minIntervalMs: Double,
    val maxIntervalMs: Double,
    val batchedShare: Double,
)

fun samplingStats(samples: List<SpiroSample>): SamplingStats {
    if (samples.size < 2) return SamplingStats(samples.size, 0.0, 0.0, 0.0, 0.0)
    val intervalsMs = (1 until samples.size).map {
        (samples[it].timestampNs - samples[it - 1].timestampNs) / 1e6
    }
    val spanS = (samples.last().timestampNs - samples.first().timestampNs) / 1e9
    return SamplingStats(
        count = samples.size,
        meanHz = (samples.size - 1) / spanS,
        minIntervalMs = intervalsMs.min(),
        maxIntervalMs = intervalsMs.max(),
        batchedShare = intervalsMs.count { it < 2.0 }.toDouble() / intervalsMs.size,
    )
}
