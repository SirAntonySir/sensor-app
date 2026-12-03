package com.bluewinglabs.sensorapp.ui.spirometry

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.bluewinglabs.sensorapp.spirometry.guided.CalibrationSetting
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedAnalysis
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Flow-volume curves re-derived from the stored raw attempts; [bestIndex] is highlighted. */
@Composable
fun AttemptCurves(
    store: SpirometrySessionStore,
    sessionId: String?,
    indices: List<Int>,
    bestIndex: Int?,
    calibration: CalibrationSetting?,
) {
    val curves by produceState<List<GuidedAnalysis.StoredCurve>?>(null, sessionId, indices, calibration) {
        value = withContext(Dispatchers.IO) {
            sessionId?.let { sid ->
                indices.mapNotNull { GuidedAnalysis.storedCurve(store, sid, it, calibration) }
            }.orEmpty()
        }
    }
    val list = curves ?: return
    if (list.isEmpty()) {
        Text("Keine auswertbare Fluss-Volumen-Kurve", style = MaterialTheme.typography.bodySmall)
        return
    }
    FlowVolumeChart(
        traces = list.map {
            FlowVolumeTrace(
                curve = it.curve,
                label = "Versuch ${it.attemptIndex + 1}",
                highlighted = it.attemptIndex == bestIndex || list.size == 1,
            )
        },
        uncalibrated = list.any { it.uncalibrated },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Key metrics of one stored attempt plus its provenance (vent time constant, litre calibration). */
@Composable
fun AttemptMetricsRow(curve: GuidedAnalysis.StoredCurve) {
    val tau = String.format(Locale.GERMAN, "%.2f", curve.boxTauS)
    val leak = if (curve.boxTauMeasured) "Box-τ $tau s" else "Box-τ $tau s (Standard)"
    val cal = curve.calibrationId ?: "unkalibriert"
    val m = curve.curve.metrics
    Text(
        "Versuch ${curve.attemptIndex + 1}: $leak, $cal",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("FVC ${fmt2(m.fvcL)} L   FEV1 ${fmt2(m.fev1L)} L   FEV1/FVC ${fmt2(m.ratioPercent)} %")
    Text("PEF ${fmt2(m.pefLs)} L/s (orientierend)")
}

private fun fmt2(v: Double) = ((v * 100).toLong() / 100.0).toString()
