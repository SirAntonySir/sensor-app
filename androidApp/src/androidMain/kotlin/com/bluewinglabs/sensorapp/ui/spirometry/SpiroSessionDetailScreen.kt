package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.SessionExporter
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedAnalysis
import com.bluewinglabs.sensorapp.spirometry.store.SessionMeta
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpiroSessionDetailScreen(sessionId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = koinInject<SpirometrySessionStore>()
    val settings = koinInject<AndroidAppSettings>()
    val calibration by settings.spiroCalibration.collectAsState()
    val scope = rememberCoroutineScope()
    val meta by produceState<SessionMeta?>(null, sessionId) {
        value = withContext(Dispatchers.IO) { store.session(sessionId) }
    }
    val indices = remember(meta) { (0 until (meta?.attemptCount ?: 0)).toList() }
    val curves by produceState<List<GuidedAnalysis.StoredCurve>>(emptyList(), meta, calibration) {
        value = withContext(Dispatchers.IO) {
            indices.mapNotNull { GuidedAnalysis.storedCurve(store, sessionId, it, calibration) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(meta?.let { formatSessionDate(it.startedAtEpochMs) } ?: "Messung") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
                    }
                },
            )
        },
    ) { padding ->
        val m = meta ?: return@Scaffold
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${m.attemptCount} Versuche, ${m.acceptedCount} akzeptabel",
                style = MaterialTheme.typography.titleSmall,
            )
            val box = m.boxCheck
            Text(boxCheckLabel(box), style = MaterialTheme.typography.bodyMedium)
            if (box != null) {
                val tau = box.tauS?.let { String.format(Locale.GERMAN, "%.1f", it) + " s" } ?: "–"
                val r2 = box.r2?.let { String.format(Locale.GERMAN, "%.2f", it) } ?: "–"
                Text(
                    "Leck-τ: $tau, R²: $r2",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AttemptCurves(store, sessionId, indices, m.bestAttemptIndex, calibration)
            curves.forEach { AttemptMetricsRow(it) }
            Button(
                onClick = {
                    scope.launch {
                        val zip = withContext(Dispatchers.IO) {
                            SessionExporter.zip(context, File(store.sessionDirPath(sessionId)), sessionId)
                        }
                        shareZip(context, zip)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Exportieren") }
        }
    }
}

// Health data leaves the phone only through this user-started share sheet.
private fun shareZip(context: android.content.Context, zip: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
    context.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Messung exportieren",
        ),
    )
}
