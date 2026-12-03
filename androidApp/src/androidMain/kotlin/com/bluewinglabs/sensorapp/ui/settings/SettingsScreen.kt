package com.bluewinglabs.sensorapp.ui.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.bluewinglabs.sensorapp.BuildConfig
import com.bluewinglabs.sensorapp.sensor.SensorLogger
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.guided.CalibrationSetting
import com.bluewinglabs.sensorapp.spirometry.guided.PromptPolicy
import org.koin.compose.koinInject
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenSensorDebug: () -> Unit,
    onOpenSpiroLab: () -> Unit = {},
    onOpenSpiroGuided: () -> Unit = {},
    onOpenSpiroSessions: () -> Unit = {},
) {
    val context = LocalContext.current
    val logger = koinInject<SensorLogger>()
    val settings = koinInject<AndroidAppSettings>()

    val forceMock by settings.forceMockSensor.collectAsState()
    // Recomputed after clear/exercises so the size + enabled state stay fresh.
    var logSize by remember { mutableStateOf(logger.sizeBytes()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Sensor data", style = MaterialTheme.typography.titleMedium)
            Text(
                if (logSize > 0) "Logged ${logSize / 1024} KB of readings" else "No sensor data logged yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = { shareLog(context, logger.filePath()) },
                enabled = logSize > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Download sensor data")
            }

            OutlinedButton(
                onClick = {
                    logger.clear()
                    logSize = logger.sizeBytes()
                },
                enabled = logSize > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Delete, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Clear log")
            }

            if (BuildConfig.DEBUG) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Developer", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Force simulated sensor")
                        Text(
                            "Use the mock breathing signal even if a barometer is present",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = forceMock,
                        onCheckedChange = { settings.setForceMockSensor(it) },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSensorDebug)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Sensor debug")
                        Text(
                            "Live pressure chart and per-session recordings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSpiroLab)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Spirometry lab")
                        Text(
                            "Record, store and analyse spirometry attempts",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSpiroGuided)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Geführte Messung")
                        Text(
                            "Vollständig geführte Spirometrie-Sitzung",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSpiroSessions)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Messungen")
                        Text(
                            "Gespeicherte Sitzungen, Diagramme, Export",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Dauer-Ansporn (Sprache) beim Ausatmen")
                    val policy by settings.promptPolicy.collectAsState()
                    Switch(
                        checked = policy == PromptPolicy.ContinuousCoaching,
                        onCheckedChange = {
                            settings.setPromptPolicy(
                                if (it) PromptPolicy.ContinuousCoaching else PromptPolicy.PausesOnly,
                            )
                        },
                    )
                }
                LitreFactorSetting(settings)
            }
        }
    }
}

@Composable
private fun LitreFactorSetting(settings: AndroidAppSettings) {
    val current by settings.spiroCalibration.collectAsState()
    var idText by remember(current) { mutableStateOf(current?.id ?: "") }
    var kText by remember(current) { mutableStateOf(current?.kLPerHpaS?.toString() ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Liter-Faktor (L/(hPa·s))")
        Text(
            "Gilt für Versuche ohne eigene Kalibrierung",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = idText,
            onValueChange = {
                idText = it
                error = null
            },
            label = { Text("Kennung") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = kText,
            onValueChange = {
                kText = it
                error = null
            },
            label = { Text("Faktor (L/(hPa·s))") },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val k = kText.trim().replace(',', '.').toDoubleOrNull()
                val id = idText.trim()
                when {
                    k == null || !k.isFinite() || k <= 0.0 -> error = "Faktor muss eine Zahl größer 0 sein"
                    id.isEmpty() -> error = "Kennung fehlt"
                    else -> {
                        error = null
                        settings.setSpiroCalibration(CalibrationSetting(id, k))
                    }
                }
            }) { Text("Speichern") }
            OutlinedButton(
                onClick = {
                    error = null
                    settings.setSpiroCalibration(null)
                    idText = ""
                    kText = ""
                },
                enabled = current != null,
            ) { Text("Entfernen") }
        }
    }
}

private fun shareLog(context: android.content.Context, path: String?) {
    val file = path?.let { File(it) } ?: return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Sensor data"))
}
