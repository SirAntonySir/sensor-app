package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.bluewinglabs.sensorapp.BuildConfig
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.analysis.*
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBuffer
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.AttemptMeta
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpirometryLabScreen(onBack: () -> Unit) {
    val provider = koinInject<SensorSourceProvider>()
    val store = koinInject<SpirometrySessionStore>()
    val settings = koinInject<AndroidAppSettings>()
    val forceMock by settings.forceMockSensor.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val buffer = remember { SpiroCaptureBuffer() }
    var recording by remember { mutableStateOf(false) }
    var sampleCount by remember { mutableStateOf(0) }
    var recordJob by remember { mutableStateOf<Job?>(null) }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var attemptIndex by remember { mutableStateOf(0) }
    var lastMetrics by remember { mutableStateOf<SpiroMetrics?>(null) }
    var lastQuality by remember { mutableStateOf<AttemptQuality?>(null) }
    var lastStats by remember { mutableStateOf<SamplingStats?>(null) }
    var sessions by remember { mutableStateOf(store.sessions()) }

    fun startRecording() {
        buffer.clear()
        sampleCount = 0
        val source = provider.createForMeasurement(forceMock)
        source.start()
        recording = true
        recordJob = scope.launch {
            try {
                source.pressureFlow.collect { reading ->
                    // Capture layer: ring buffer only, no computation (spec §7)
                    buffer.add(SpiroSample(reading.timestampNs, reading.pressure))
                    sampleCount = buffer.size
                }
            } finally {
                source.stop()
            }
        }
    }

    fun stopRecording() {
        recordJob?.cancel()
        recordJob = null
        recording = false
        val samples = buffer.snapshot()
        if (samples.size < 10) return

        val sid = sessionId ?: run {
            val meta = store.startSession(System.currentTimeMillis())
            sessionId = meta.id
            attemptIndex = 0
            meta.id
        }
        val baseline = SignalProcessing.baseline(samples)
        store.appendAttempt(
            sid, samples,
            AttemptMeta(
                index = attemptIndex,
                startedAtEpochMs = System.currentTimeMillis(),
                sensorSource = if (forceMock || !provider.barometerAvailable) "mock" else "barometer",
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
                appVersion = BuildConfig.VERSION_NAME ?: "dev",
                analysisVersion = SPIRO_ANALYSIS_VERSION,
                calibrationLPerHpa = DEFAULT_K_L_PER_HPA,
                baselinePressureHpa = baseline,
            ),
        )
        attemptIndex++
        sessions = store.sessions()

        try {
            val series = SignalProcessing.toSeries(samples, baseline)
            lastMetrics = ManoeuvreAnalyzer.analyze(series)
            lastQuality = lastMetrics?.let { QualityChecker.check(series, it) }
            lastStats = samplingStats(samples)
        } catch (e: IllegalArgumentException) {
            // Too few distinct timestamps to analyze (e.g. stalled mock source)
            lastMetrics = null
            lastQuality = null
            lastStats = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spirometry lab") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { if (recording) stopRecording() else startRecording() }) {
                        Text(if (recording) "Stop attempt" else "Record attempt")
                    }
                    Spacer(Modifier.width(16.dp))
                    Text(if (recording) "$sampleCount samples…" else "idle")
                }
            }
            lastStats?.let { s ->
                item {
                    Card {
                        Column(Modifier.padding(12.dp)) {
                            Text("Sampling", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "n=${s.count}  mean=${fmt(s.meanHz)} Hz  " +
                                    "min=${fmt(s.minIntervalMs)} ms  max=${fmt(s.maxIntervalMs)} ms",
                            )
                            Text(
                                "batched share: ${fmt(s.batchedShare * 100)} % " +
                                    "(spec §10: >0 hints at interpolated timestamps)",
                            )
                        }
                    }
                }
            }
            lastMetrics?.let { m ->
                item {
                    Card {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                "Last attempt (uncalibrated k)",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text("FVC ${fmt(m.fvcL)} L   FEV1 ${fmt(m.fev1L)} L   FEV1/FVC ${fmt(m.ratioPercent)} %")
                            Text("PEF ${fmt(m.pefLs)} L/s (orientierend)   FET ${fmt(m.fetS)} s   BEV ${fmt(m.bevL)} L")
                            Text(if (m.plateauReached) "Plateau erreicht" else "Kein Plateau")
                            lastQuality?.let { q ->
                                Text(if (q.acceptable) "Versuch akzeptabel" else "Versuch verworfen")
                                q.issues.forEach { Text("• ${feedbackDe(it)}") }
                            }
                        }
                    }
                }
            } ?: item { Text("No analyzable attempt yet.") }
            item { Text("Sessions", style = MaterialTheme.typography.titleMedium) }
            items(sessions) { session ->
                Card {
                    Row(
                        Modifier
                            .padding(12.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${session.id}  (${session.attemptCount} attempts)")
                        TextButton(onClick = {
                            if (session.attemptCount > 0) {
                                shareCsv(
                                    context,
                                    store.attemptCsvPath(session.id, session.attemptCount - 1),
                                )
                            }
                        }) { Text("Share") }
                    }
                }
            }
        }
    }
}

private fun fmt(v: Double) = ((v * 100).toLong() / 100.0).toString()

private fun shareCsv(context: android.content.Context, path: String) {
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        File(path),
    )
    context.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Share attempt CSV",
        ),
    )
}
