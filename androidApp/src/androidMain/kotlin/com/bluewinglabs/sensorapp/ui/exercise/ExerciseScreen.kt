package com.bluewinglabs.sensorapp.ui.exercise

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bluewinglabs.sensorapp.BuildConfig
import com.bluewinglabs.sensorapp.engine.*
import com.bluewinglabs.sensorapp.model.ExerciseType
import com.bluewinglabs.sensorapp.model.StepConfig
import com.bluewinglabs.sensorapp.pipeline.BreathDetector
import com.bluewinglabs.sensorapp.sensor.LoggingSensorSource
import com.bluewinglabs.sensorapp.sensor.SensorLogger
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.ui.animation.ExerciseAnimationRouter
import com.bluewinglabs.sensorapp.ui.exerciseIconDrawable
import com.bluewinglabs.sensorapp.viewmodel.SensorViewModel
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

private enum class ScreenPhase { Instructions, Calibration, Countdown, Active, Complete }

@Composable
fun ExerciseScreen(exerciseName: String, unitId: Int, viewModel: SensorViewModel, onFinish: () -> Unit) {
    val provider = koinInject<SensorSourceProvider>()
    val settings = koinInject<AndroidAppSettings>()
    val forceMock by settings.forceMockSensor.collectAsState()

    // No real barometer and not forced to mock: don't fake an exercise.
    if (!provider.barometerAvailable && !forceMock) {
        BarometerUnavailableContent(
            allowMock = BuildConfig.DEBUG,
            onUseMock = { settings.setForceMockSensor(true) },
            onBack = onFinish,
        )
        return
    }

    ExerciseRunner(exerciseName, unitId, viewModel, provider, forceMock, onFinish)
}

@Composable
private fun ExerciseRunner(
    exerciseName: String,
    unitId: Int,
    viewModel: SensorViewModel,
    provider: SensorSourceProvider,
    forceMock: Boolean,
    onFinish: () -> Unit,
) {
    val exerciseType = exerciseTypeFromName(exerciseName)
    val scope = rememberCoroutineScope()
    val logger = koinInject<SensorLogger>()

    val usingBarometer = !forceMock && provider.barometerAvailable
    val sensor = remember {
        val label = if (usingBarometer) "barometer" else "mock"
        LoggingSensorSource(provider.create(forceMock), logger, label, exerciseName)
            .also { it.start() }
    }
    val breathDetector = remember { BreathDetector(sensor) }

    val engine = remember {
        ExerciseEngineFactory.create(
            type = exerciseType,
            breathDetector = breathDetector,
            config = configForExercise(exerciseName),
            scope = scope,
        )
    }

    val engineState by engine.state.collectAsState()
    val calibration by viewModel.calibration.collectAsState()
    // Blow exercises scale their targets to the user's calibrated max exhale.
    // The mock sine is too faint to calibrate against, so it keeps the default.
    val needsCalibration = usingBarometer && exerciseType in BLOW_EXERCISES
    var screenPhase by remember { mutableStateOf(ScreenPhase.Instructions) }
    var countdown by remember { mutableIntStateOf(3) }

    LaunchedEffect(screenPhase) {
        if (screenPhase == ScreenPhase.Countdown) {
            countdown = 3
            repeat(3) {
                delay(1000)
                countdown--
            }
            engine.start(calibration)
            screenPhase = ScreenPhase.Active
        }
    }

    LaunchedEffect(engineState) {
        if (engineState is ExerciseState.Complete) {
            viewModel.recordCompletion(exerciseName, unitId)
            screenPhase = ScreenPhase.Complete
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            engine.stop()
            sensor.stop()
        }
    }

    // Remember the last Active animation state so the visual can keep
    // playing after the engine has flipped to Complete (or after the user
    // hits Finish, which freezes the engine state).
    var lastAnim by remember { mutableStateOf<AnimationState?>(null) }
    LaunchedEffect(engineState) {
        (engineState as? ExerciseState.Active)?.let { lastAnim = it.animationState }
    }
    val displayedAnim = (engineState as? ExerciseState.Active)?.animationState ?: lastAnim

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Background animation layer — call site is stable across Active
            // and Complete so seed/frame state survives the phase change.
            val showAnim = screenPhase == ScreenPhase.Active || screenPhase == ScreenPhase.Complete
            if (showAnim && displayedAnim != null) {
                ExerciseAnimationRouter(displayedAnim, Modifier.fillMaxSize())
            }

            when (screenPhase) {
                ScreenPhase.Instructions -> InstructionsContent(
                    exerciseName = exerciseName,
                    onStart = {
                        val calibrate = needsCalibration && calibration == null
                        screenPhase = if (calibrate) ScreenPhase.Calibration else ScreenPhase.Countdown
                    },
                    onRecalibrate = if (needsCalibration && calibration != null) {
                        { screenPhase = ScreenPhase.Calibration }
                    } else {
                        null
                    },
                )
                ScreenPhase.Calibration -> CalibrationContent(
                    breathDetector = breathDetector,
                    onCalibrated = {
                        viewModel.setCalibration(it)
                        screenPhase = ScreenPhase.Countdown
                    },
                )
                ScreenPhase.Countdown -> CountdownContent(countdown)
                ScreenPhase.Active -> ActiveOverlay(
                    exerciseName = exerciseName,
                    useIntensitySlider = exerciseName in setOf("Dandelion", "Candle", "Windmill", "FloatBall"),
                    onIntensity = { engine.onVirtualIntensity(it) },
                    onBlow = { engine.onVirtualBlow() },
                )
                ScreenPhase.Complete -> CompleteOverlay(
                    result = (engineState as? ExerciseState.Complete)?.result,
                    onDone = onFinish,
                )
            }
        }
    }
}

@Composable
private fun BarometerUnavailableContent(allowMock: Boolean, onUseMock: () -> Unit, onBack: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Default.SensorsOff,
                null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(72.dp),
            )
            Spacer(Modifier.height(24.dp))
            Text("Barometer unavailable", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "This device has no pressure sensor, so breathing exercises can't be driven by the barometer.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(48.dp))
            if (allowMock) {
                Button(onClick = onUseMock, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Text("Continue with simulated sensor", Modifier.padding(vertical = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                Text("Back", Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun InstructionsContent(exerciseName: String, onStart: () -> Unit, onRecalibrate: (() -> Unit)?) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val iconRes = exerciseIconDrawable(exerciseName)
        if (iconRes != null) {
            Image(painterResource(iconRes), null, modifier = Modifier.size(80.dp))
        } else {
            Icon(
                exerciseIcon(exerciseName),
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(80.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "Get ready for $exerciseName",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            exerciseDescription(exerciseName),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(48.dp))
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Text("Start Exercise", Modifier.padding(vertical = 8.dp))
        }
        if (onRecalibrate != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRecalibrate) { Text("Recalibrate breath strength") }
        }
    }
}

/**
 * One maximal blow sets the 100 % that the blow exercises scale against. If no
 * blow arrives, the user can retry or continue with the default scale.
 */
@Composable
private fun CalibrationContent(breathDetector: BreathDetector, onCalibrated: (CalibrationData?) -> Unit) {
    val scope = rememberCoroutineScope()
    val calibrator = remember { ExhaleCalibrator(breathDetector, scope) }
    val state by calibrator.state.collectAsState()

    LaunchedEffect(Unit) { calibrator.start() }
    DisposableEffect(Unit) { onDispose { calibrator.stop() } }
    LaunchedEffect(state) {
        (state as? CalibrationState.Done)?.let {
            delay(600) // let the user see the blow registered
            onCalibrated(it.calibration)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.Air, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(80.dp))
        Spacer(Modifier.height(24.dp))
        Text("Calibration", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        val message = when (state) {
            CalibrationState.WaitingForBlow -> "Take a deep breath, then blow once as hard as you can."
            is CalibrationState.Blowing -> "Keep blowing…"
            is CalibrationState.Done -> "Got it!"
            CalibrationState.NoBlow -> "No blow detected. Blow closer to the sensor and try again."
        }
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (state == CalibrationState.NoBlow) {
            Spacer(Modifier.height(48.dp))
            Button(
                onClick = { calibrator.start() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Try again", Modifier.padding(vertical = 8.dp))
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { onCalibrated(null) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Continue without calibration", Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun CountdownContent(countdown: Int) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("$countdown", fontSize = 120.sp, color = MaterialTheme.colorScheme.primary)
        Text(
            "Get ready...",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ActiveOverlay(
    exerciseName: String,
    useIntensitySlider: Boolean,
    onIntensity: (Float) -> Unit,
    onBlow: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (useIntensitySlider) {
                var intensity by remember { mutableFloatStateOf(0f) }
                Text(
                    "Intensity: ${intensity.toInt()}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = intensity,
                    onValueChange = {
                        intensity = it
                        onIntensity(it)
                    },
                    valueRange = 0f..100f,
                )
            } else {
                Button(onClick = onBlow, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Default.Air, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Blow", Modifier.padding(vertical = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun CompleteOverlay(result: ExerciseResultData?, onDone: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Card {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.CheckCircle,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(56.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text("Exercise Complete!", style = MaterialTheme.typography.headlineSmall)
                if (result != null) {
                    Spacer(Modifier.height(16.dp))
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        result.capacity?.let {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Capacity", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${it.toInt()}", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        result.breathCount?.let {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Breaths", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("$it", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        result.timeInGreenMs?.let {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Time in zone", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${it / 1000}s", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Result", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                if (result.success) "Success" else "Try again",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Text("Done", Modifier.padding(vertical = 8.dp))
        }
    }
}

private val BLOW_EXERCISES = setOf(
    ExerciseType.Candle,
    ExerciseType.Windmill,
    ExerciseType.Dandelion,
    ExerciseType.FloatBall,
)

private fun exerciseTypeFromName(name: String) = when (name) {
    "Candle" -> ExerciseType.Candle
    "Windmill" -> ExerciseType.Windmill
    "Dandelion" -> ExerciseType.Dandelion
    "FloatBall" -> ExerciseType.FloatBall
    "MIE" -> ExerciseType.CountingBreaths
    else -> ExerciseType.TimedBreaths
}

private fun configForExercise(name: String): StepConfig = when {
    name.contains("-") -> {
        val parts = name.split("-").mapNotNull { it.toIntOrNull() }
        StepConfig(
            inhaleDuration = parts.getOrNull(0) ?: 4,
            holdDuration = parts.getOrNull(1) ?: 0,
            exhaleDuration = parts.getOrNull(2) ?: 4,
            breathCount = 5,
        )
    }
    else -> StepConfig(breathCount = 5)
}

private fun exerciseIcon(name: String) = when (name) {
    "Candle" -> Icons.Default.LocalFireDepartment
    "Windmill" -> Icons.Default.Air
    "Dandelion" -> Icons.Default.Spa
    "FloatBall" -> Icons.Default.Speed
    "MIE" -> Icons.Default.MonitorHeart
    else -> Icons.Default.Timer
}

private fun exerciseDescription(name: String) = when (name) {
    "Candle" -> "Blow steadily to extinguish the candle flame."
    "Windmill" -> "Blow to spin the windmill blades as fast as you can."
    "Dandelion" -> "Blow the dandelion seeds away with a sustained breath."
    "FloatBall" -> "Sustain a steady breath to keep the ball floating at the top."
    "MIE" -> "Breathe in and out as deeply as you can."
    else -> "Follow the breathing pattern shown on screen."
}
