package com.bluewinglabs.sensorapp.ui.spirometry

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckMeta
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import com.bluewinglabs.sensorapp.spirometry.store.SessionMeta
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date

internal fun boxCheckLabel(boxCheck: BoxCheckMeta?): String = when (boxCheck?.status) {
    null -> "kein Box-Check"
    BoxCheckStatus.Ok -> "Belüftung frei"
    BoxCheckStatus.Blocked -> "Belüftung zu langsam"
    BoxCheckStatus.Leaky -> "Box undicht (alt)"
    BoxCheckStatus.PoorFit, BoxCheckStatus.NoBlow -> "Box-τ Standard"
}

internal fun formatSessionDate(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpiroSessionListScreen(onBack: () -> Unit, onOpenSession: (String) -> Unit) {
    val store = koinInject<SpirometrySessionStore>()
    val sessions by produceState<List<SessionMeta>?>(null) {
        value = withContext(Dispatchers.IO) { store.sessions() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Messungen") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
                    }
                },
            )
        },
    ) { padding ->
        val list = sessions
        when {
            list == null -> Unit
            list.isEmpty() -> Text(
                "Noch keine Messungen",
                modifier = Modifier.padding(padding).padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                items(list, key = { it.id }) { meta ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSession(meta.id) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(formatSessionDate(meta.startedAtEpochMs), style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${meta.attemptCount} Versuche, ${meta.acceptedCount} akzeptabel",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                boxCheckLabel(meta.boxCheck),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
