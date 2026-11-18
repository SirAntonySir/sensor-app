package com.bluewinglabs.sensorapp.ui.spirometry

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bluewinglabs.sensorapp.BuildConfig
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.SpiroSessionService
import com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluator
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.guided.BoxCheckMachine
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachine
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedPromptsDe
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedSessionConductor
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedTuning
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun GuidedMeasurementScreen(onBack: () -> Unit) {
    val provider = koinInject<SensorSourceProvider>()
    val store = koinInject<SpirometrySessionStore>()
    val settings = koinInject<AndroidAppSettings>()
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val forceMock = settings.forceMockSensor.value
    val player = remember { PromptPlayer(context) }
    val calibration = remember { settings.spiroCalibration.value }

    val conductor = remember {
        GuidedSessionConductor(
            store = store,
            policy = settings.promptPolicy.value,
            nowEpochMs = { System.currentTimeMillis() },
            sensorSource = if (forceMock || !provider.barometerAvailable) "mock" else "barometer",
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = BuildConfig.VERSION_NAME ?: "dev",
            referencePeakHpa = settings.spiroReferencePeakHpa.value,
            calibration = calibration,
            onReferencePeak = { settings.setSpiroReferencePeakHpa(it) },
        )
    }
    var phase by remember {
        mutableStateOf<GuidedSessionConductor.SessionPhase>(GuidedSessionConductor.SessionPhase.Preparation)
    }
    var lastSampleAtMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var stalled by remember { mutableStateOf(false) }
    // Rolling overpressure window for the minimal P5 live line (design §4).
    val liveLine = remember { ArrayDeque<Float>() }

    DisposableEffect(Unit) {
        val savedOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        SpiroSessionService.start(context)
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity?.let {
            WindowCompat.getInsetsController(it.window, it.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        runCatching { activity?.startLockTask() } // §4 screen pinning; user may decline
        val source = provider.createForMeasurement(forceMock)
        source.start()
        val job = scope.launch {
            source.pressureFlow.collect { r ->
                lastSampleAtMs = System.currentTimeMillis()
                stalled = false
                val events = conductor.onSample(SpiroSample(r.timestampNs, r.pressure))
                player.play(events)
                val p = conductor.phase
                if (p is GuidedSessionConductor.SessionPhase.InAttempt &&
                    p.phase is GuidedAttemptMachine.Phase.ForcedExhale
                ) {
                    liveLine.addLast(r.pressure.toFloat())
                    if (liveLine.size > 400) liveLine.removeFirst()
                } else if (liveLine.isNotEmpty() && p !is GuidedSessionConductor.SessionPhase.InAttempt) {
                    liveLine.clear()
                }
                phase = p
            }
        }
        val stallJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(500)
                stalled = System.currentTimeMillis() - lastSampleAtMs >
                    (GuidedTuning.STALL_NOTICE_S * 1000).toLong()
            }
        }
        onDispose {
            job.cancel()
            stallJob.cancel()
            source.stop()
            runCatching { activity?.stopLockTask() }
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.let {
                WindowCompat.getInsetsController(it.window, it.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            savedOrientation?.let { activity?.requestedOrientation = it }
            SpiroSessionService.stop(context)
            player.release()
        }
    }

    // Hands-free: release pinning/immersive mode once the session is over so "Fertig" and navigation work.
    val sessionOver = phase is GuidedSessionConductor.SessionPhase.Complete ||
        phase is GuidedSessionConductor.SessionPhase.Stopped
    LaunchedEffect(sessionOver) {
        if (sessionOver) {
            runCatching { activity?.stopLockTask() }
            activity?.let {
                WindowCompat.getInsetsController(it.window, it.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) conductor.abortAttempt() // Review Focus 5
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (stalled) {
            Text("Keine Sensordaten — Box und App prüfen.", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(12.dp))
        }
        when (val p = phase) {
            is GuidedSessionConductor.SessionPhase.Preparation -> {
                Text(GuidedPromptsDe.PREPARATION, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(24.dp))
                Button(onClick = {
                    conductor.confirmPreparation()
                    phase = conductor.phase
                }) { Text("Los geht's") }
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onBack) { Text("Zurück") }
            }
            is GuidedSessionConductor.SessionPhase.BoxCheck -> {
                Text(p.instructionDe, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(24.dp))
                val progress = when (val bp = p.phase) {
                    is BoxCheckMachine.Phase.Zeroing -> bp.progress
                    is BoxCheckMachine.Phase.Blow -> bp.progress
                    is BoxCheckMachine.Phase.Hold -> bp.progress
                    else -> null
                }
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0.0, 1.0).toFloat() },
                        modifier = Modifier.fillMaxWidth()
                            .height(if (p.phase is BoxCheckMachine.Phase.Zeroing) 8.dp else 16.dp),
                    )
                }
            }
            is GuidedSessionConductor.SessionPhase.BoxRelease ->
                Text(p.instructionDe, style = MaterialTheme.typography.titleLarge)
            is GuidedSessionConductor.SessionPhase.InAttempt -> {
                Text(p.instructionDe, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(24.dp))
                when (val mp = p.phase) {
                    is GuidedAttemptMachine.Phase.Ready ->
                        LinearProgressIndicator(
                            progress = { mp.progress.toFloat() },
                            modifier = Modifier.fillMaxWidth().height(16.dp),
                        )
                    is GuidedAttemptMachine.Phase.Zeroing ->
                        LinearProgressIndicator(
                            progress = { mp.progress.toFloat() },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                        )
                    is GuidedAttemptMachine.Phase.Tidal -> {
                        LinearProgressIndicator(
                            progress = { mp.cycles.toFloat() / GuidedTuning.TIDAL_CYCLES },
                            modifier = Modifier.fillMaxWidth().height(16.dp),
                        )
                        Text("Atemzug ${mp.cycles + 1} von ${GuidedTuning.TIDAL_CYCLES}")
                    }
                    is GuidedAttemptMachine.Phase.MaxInhale -> {
                        // Bar fills live with the inhale depth.
                        LinearProgressIndicator(
                            progress = { mp.progress.toFloat() },
                            modifier = Modifier.fillMaxWidth().height(16.dp),
                        )
                        Text("Einatmen, bis der Balken voll ist")
                    }
                    is GuidedAttemptMachine.Phase.ForcedExhale -> {
                        LinearProgressIndicator(
                            progress = {
                                (mp.sinceStartS / GuidedTuning.LIVE_MIN_EXHALE_S)
                                    .coerceIn(0.0, 1.0).toFloat()
                            },
                            modifier = Modifier.fillMaxWidth().height(16.dp),
                        )
                        Text("Pusten, bis der Balken voll ist — und weiter!")
                        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
                            if (liveLine.size > 1) {
                                val min = liveLine.min()
                                val max = (liveLine.max() - min).coerceAtLeast(1f)
                                val path = Path()
                                liveLine.forEachIndexed { i, v ->
                                    val x = size.width * i / (liveLine.size - 1)
                                    val y = size.height * (1f - (v - min) / max)
                                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                drawPath(path, Color(0xFF1B5E86), style = Stroke(width = 4f))
                            }
                        }
                        Text("${(mp.sinceStartS * 10).toInt() / 10.0} s")
                    }
                    is GuidedAttemptMachine.Phase.ForcedInhale ->
                        Text(if (mp.sinceStartS > 0.0) "Weiter einatmen, ganz voll!" else "Jetzt kräftig einatmen!")
                    is GuidedAttemptMachine.Phase.Recovery -> {
                        LinearProgressIndicator(
                            progress = {
                                (1.0 - mp.remainingS / GuidedTuning.RECOVERY_S)
                                    .coerceIn(0.0, 1.0).toFloat()
                            },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                        )
                        Text("Noch ${mp.remainingS.toInt() + 1} s")
                    }
                    else -> Unit
                }
            }
            is GuidedSessionConductor.SessionPhase.Feedback -> {
                Text("Versuch ${p.attemptIndex + 1}", style = MaterialTheme.typography.titleMedium)
                p.metrics?.let { m ->
                    Text("FVC ${fmt2(m.fvcL)} L   FEV1 ${fmt2(m.fev1L)} L   FEV1/FVC ${fmt2(m.ratioPercent)} %")
                    Text("PEF ${fmt2(m.pefLs)} L/s (orientierend)   FET ${fmt2(m.fetS)} s")
                }
                Text(if (p.quality?.acceptable == true) "Versuch akzeptabel" else "Versuch verworfen")
                p.feedbackDe.forEach { Text("• $it") }
                Spacer(Modifier.height(16.dp))
                AttemptCurves(store, conductor.sessionId, listOf(p.attemptIndex), p.attemptIndex, calibration)
                Spacer(Modifier.height(24.dp))
                Text("Weiter in ${p.autoAdvanceInS} s", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = {
                    conductor.confirmFeedback()
                    phase = conductor.phase
                }) { Text("Überspringen") }
            }
            is GuidedSessionConductor.SessionPhase.Pause -> {
                LinearProgressIndicator(
                    progress = {
                        (1f - p.remainingS.toFloat() / SessionEvaluator.MIN_PAUSE_S).coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text("Pause — nächster Versuch in ${p.remainingS} s", style = MaterialTheme.typography.titleLarge)
            }
            is GuidedSessionConductor.SessionPhase.Complete -> {
                Text("Sitzung abgeschlossen", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${p.evaluation.acceptableCount} akzeptable Versuche" +
                        (p.evaluation.bestAttemptIndex?.let { ", bester: Versuch ${it + 1}" } ?: ""),
                )
                Spacer(Modifier.height(16.dp))
                AttemptCurves(
                    store,
                    conductor.sessionId,
                    p.outcomes.map { it.index },
                    p.evaluation.bestAttemptIndex,
                    calibration,
                )
                Spacer(Modifier.height(24.dp))
                Button(onClick = onBack) { Text("Fertig") }
            }
            is GuidedSessionConductor.SessionPhase.Stopped -> {
                Text(p.messageDe, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                AttemptCurves(
                    store,
                    conductor.sessionId,
                    p.outcomes.map { it.index },
                    conductor.sessionId?.let { store.session(it)?.bestAttemptIndex },
                    calibration,
                )
                Spacer(Modifier.height(24.dp))
                Button(onClick = onBack) { Text("Fertig") }
            }
        }
    }
}

private fun fmt2(v: Double) = ((v * 100).toLong() / 100.0).toString()
