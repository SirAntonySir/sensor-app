package com.bluewinglabs.sensorapp.ui.debug

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bluewinglabs.sensorapp.sensor.DebugSessionInfo
import com.bluewinglabs.sensorapp.sensor.DebugSessionStore
import com.bluewinglabs.sensorapp.sensor.PressureReading
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Chart shows the last 30 s of readings; sessions record everything. */
private const val WINDOW_MS = 30_000L

/**
 * Developer-facing live view of the raw pressure signal: rolling line chart,
 * numeric readouts, and a list of recorded debug sessions. Recording runs
 * whenever the screen is STARTED; each foreground stretch becomes one CSV
 * session in [DebugSessionStore].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorDebugScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val provider = koinInject<SensorSourceProvider>()
    val settings = koinInject<AndroidAppSettings>()
    val store = koinInject<DebugSessionStore>()

    val forceMock by settings.forceMockSensor.collectAsState()
    val usingBarometer = !forceMock && provider.barometerAvailable
    val sourceLabel = if (usingBarometer) "barometer" else "mock"

    var samples by remember { mutableStateOf(emptyList<PressureReading>()) }
    var sessions by remember { mutableStateOf(store.sessions()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(sourceLabel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val window = SampleWindow(WINDOW_MS)
            val source = provider.create(forceMock)
            val session = store.startSession(sourceLabel, System.currentTimeMillis())
            source.start()
            try {
                source.pressureFlow.collect { reading ->
                    window.add(reading)
                    session.append(reading)
                    samples = window.samples
                }
            } finally {
                source.stop()
                session.finish()
                sessions = store.sessions()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sensor debug") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    samples.lastOrNull()?.let { format(it.pressure, decimals = 3) + " hPa" } ?: "— hPa",
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                )
                SuggestionChip(onClick = {}, label = { Text(sourceLabel) })
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                PressureChart(
                    samples = samples,
                    windowMs = WINDOW_MS,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .padding(8.dp),
                )
            }

            StatsRow(samples)

            HorizontalDivider()
            Text("Recorded sessions", style = MaterialTheme.typography.titleMedium)
            if (sessions.isEmpty()) {
                Text(
                    "No saved sessions yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(sessions, key = { it.startedAtMs }) { info ->
                    SessionRow(
                        info = info,
                        onShare = { shareSession(context, info) },
                        onDelete = {
                            store.delete(info)
                            sessions = store.sessions()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsRow(samples: List<PressureReading>) {
    val min = samples.minOfOrNull { it.pressure }
    val max = samples.maxOfOrNull { it.pressure }
    val hz = if (samples.size >= 2) {
        val spanMs = samples.last().timestampMs - samples.first().timestampMs
        if (spanMs > 0) (samples.size - 1) * 1000.0 / spanMs else null
    } else null

    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
        Stat("min", min?.let { format(it, 3) } ?: "—")
        Stat("max", max?.let { format(it, 3) } ?: "—")
        Stat("Δ", if (min != null && max != null) format(max - min, 3) else "—")
        Stat("rate", hz?.let { format(it, 1) + " Hz" } ?: "—")
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun SessionRow(info: DebugSessionInfo, onShare: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(sessionDateFormat.format(Date(info.startedAtMs)))
            Text(
                "${info.sizeBytes / 1024} KB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onShare) {
            Icon(Icons.Default.Share, contentDescription = "Share session")
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, contentDescription = "Delete session")
        }
    }
}

/**
 * Line chart of [samples] over the trailing [windowMs]. Y auto-scales to the
 * window's min/max but never below [MIN_SPAN_HPA], so sensor noise on a flat
 * signal doesn't fill the full height.
 */
@Composable
private fun PressureChart(samples: List<PressureReading>, windowMs: Long, modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)

    Canvas(modifier) {
        for (i in 1..3) {
            val y = size.height * i / 4f
            drawLine(gridColor, start = androidx.compose.ui.geometry.Offset(0f, y), end = androidx.compose.ui.geometry.Offset(size.width, y))
        }
        if (samples.size < 2) return@Canvas

        var min = samples.minOf { it.pressure }
        var max = samples.maxOf { it.pressure }
        if (max - min < MIN_SPAN_HPA) {
            val mid = (min + max) / 2
            min = mid - MIN_SPAN_HPA / 2
            max = mid + MIN_SPAN_HPA / 2
        }
        val newest = samples.last().timestampMs
        val xStart = newest - windowMs

        val path = Path()
        samples.forEachIndexed { i, reading ->
            val x = (reading.timestampMs - xStart).toFloat() / windowMs * size.width
            val y = size.height * (1f - ((reading.pressure - min) / (max - min)).toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path,
            lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

private const val MIN_SPAN_HPA = 0.05

private val sessionDateFormat = SimpleDateFormat("MMM d, HH:mm:ss", Locale.US)

private fun format(value: Double, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", value)

private fun shareSession(context: Context, info: DebugSessionInfo) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", info.file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Debug session"))
}
