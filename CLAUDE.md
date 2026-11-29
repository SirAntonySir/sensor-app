# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Kotlin Multiplatform breathing-exercise app with two consumer apps (Android, iOS) sharing engine, pipeline, and animation code from `:shared`. The barometer (or BLE pressure sensor) drives per-exercise state machines; visual feedback is rendered entirely in Compose Multiplatform — each exercise has its own dedicated `@Composable` that consumes a `breath: Float` (0..100) plus a one-shot end trigger and draws procedurally to a `Canvas`.

## Build & Run

Gradle wrapper builds Android and the shared Kotlin/Native framework. iOS is generated from `iosApp/project.yml` via XcodeGen; the Xcode build then triggers Gradle to (re)build the framework via a pre-build script.

```bash
# Android
./gradlew :androidApp:installDebug                  # build + install to connected device/emulator
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64  # build the iOS framework manually

# Tests
./gradlew :shared:allTests                          # run multiplatform tests (commonTest)
./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.pipeline.BreathDetectorTest  # single class

# iOS — regenerate the Xcode project after touching project.yml
cd iosApp && xcodegen generate                      # then open SensorApp.xcodeproj
# Building the iOS target in Xcode runs the Gradle linkDebugFrameworkIosSimulatorArm64 task
# automatically (preBuildScripts) and copies Compose resources into the .app (postBuildScripts).

# Exercise icons — re-render the prebaked PNG icons from the animation art
./gradlew :shared:bakeExerciseIcons                 # writes Android drawables + iOS imagesets

# Lint — ktlint on all modules; pre-existing violations frozen in <module>/config/ktlint/baseline.xml
./gradlew ktlintCheck                               # what CI runs (.github/workflows/ci.yml)
# The baseline matches by line/column: editing a baselined file can resurface its old
# violations — fix them in the touched code (don't regenerate the baseline to hide them).
```

JDK 21 is required (`jvmTarget = "21"`, `JavaVersion.VERSION_21`). Android `compileSdk = 36`, `minSdk = 26`. iOS deployment target 17.0, Swift 6.0, Xcode 26.2.

## Architecture

### Module layout

`settings.gradle.kts` only includes `:shared` and `:androidApp`. All shared code lives directly in `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/` (the per-module split sketched in `docs/archive/IMPLEMENTATION_PLAN.md` Phase 3 was never done).

Active source roots:
- `shared/src/commonMain` — engines, sensor abstraction, pipeline, models, shared Compose UI
- `shared/src/{androidMain,iosMain}` — `expect`/`actual` (e.g. `Time.kt`) and iOS Compose entry points
- `androidApp/src/androidMain` — `MainActivity`, NavGraph, screens, `SensorViewModel`
- `iosApp/iosApp` — SwiftUI views, Swift `SensorViewModel`, `ComposeAnimationView` SwiftUI bridge
- `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/ui/animation/<exercise>/` — per-exercise Compose animation, one folder per exercise

### Exercise engine pipeline

This is the central abstraction; touching engines means understanding all of it.

`SensorSource` (`shared/.../sensor/SensorSource.kt`) emits `PressureReading(pressure: Double /* hPa */, timestampMs: Long)` at ~50 Hz. `MockSensorSource` (commonMain) emits a sine wave for emulator/dev use. Real hardware sources are wired per platform: `AndroidBarometerSource` (androidMain, `SensorManager`/`Sensor.TYPE_PRESSURE`) and `IosBarometerSource` (iosMain, CoreMotion `CMAltimeter`, converting kPa→hPa). `SensorSourceProvider` / `BaseSensorSourceProvider` picks real-vs-mock: Android resolves it via Koin (`SensorApp` + `androidSensorModule`); iOS constructs `IosSensorSourceProvider()` directly in Swift. When a device has no barometer, `ExerciseScreen`/`ExerciseView` show a "barometer unavailable" state, with a DEBUG-only "simulated sensor" fallback so emulators/Simulator still work. iOS needs `NSMotionUsageDescription` (set in `project.yml`).

`BreathDetector` (`shared/.../pipeline/BreathDetector.kt`) consumes pressure readings and produces breath events (`Inhale`/`Exhale` carry `deltaHpa` against the rest baseline). The baseline starts at the first reading, low-pass-tracks ambient drift only while idle, and re-zeroes an offset that persists past `STUCK_REZERO_MS` (20 s) — so sustained blows longer than that get re-zeroed.

**Calibration & scale.** Blow engines (Candle, Windmill, Dandelion, FloatBall) work in percent of `CalibrationData.maxExhaleHpa` — the same 0..100 `breath` scale the animations take — and publish that as `AnimationState.pressure`. `ExhaleCalibrator` (`shared/.../engine/`) measures it from one maximal blow at the start of a session (both apps show a Calibration phase before the countdown; the view model holds the result in memory; mock sensor skips it). Uncalibrated falls back to `DEFAULT_MAX_EXHALE_HPA`. Engine targets are named `TARGET_PCT` constants; engine timing uses sensor timestamps, not wall clock, so tests replay scripted traces (`commonTest/.../pipeline/ScriptedSensorSource.kt`, `TraceBuilder`). Engines end collection at `Complete` via `takeWhile` — `job.cancel()` alone lets buffered events overwrite it.

`ExerciseEngineFactory.create()` (`shared/.../engine/ExerciseEngineFactory.kt`) dispatches `ExerciseType` → one of 6 engines (`Candle`, `Windmill`, `Dandelion`, `FloatBall`, `CountingBreaths`, `TimedBreaths`). Each engine exposes `state: StateFlow<ExerciseState>` (`Idle | Active(AnimationState) | Complete(ExerciseResultData)`).

Both platforms collect that `StateFlow` and route it to a single shared Compose renderer:
- **Android** calls `ExerciseAnimationRouter` directly from `ExerciseScreen.kt`.
- **iOS** embeds the same router via `ExerciseAnimationViewController(...)` in `shared/src/iosMain/.../ComposeViewControllers.kt` — wrapped on the SwiftUI side as `ComposeAnimationView` (a `UIViewControllerRepresentable`). There is no SwiftUI-specific animation code anymore.

`ExerciseAnimationRouter` (`shared/.../ui/animation/`) special-cases `CountingBreaths` and `TimedBreaths` (which are timer-based, no rig needed) and delegates everything else to `BreathRigView`, which `when`-dispatches on the `AnimationState` subclass to the matching exercise composable.

### Exercise animations

Each exercise has a self-contained `@Composable` under `shared/.../ui/animation/<name>/`. The composable owns its own particle state, frame loop (`withFrameNanos`), and `Canvas` drawing. There is no shared rig engine or `DrawList` indirection — by convention every animation accepts:

- `breath: Float` (0..100) — drives sway, depth, particle behaviour.
- `endTrigger: Int` — bump to fire a one-shot release/end-of-breath burst (Compose `LaunchedEffect(endTrigger)`). `BreathRigView` increments this on the rising edge into `DandelionStage.FullBlown` (or the equivalent stage for other exercises).
- `modifier: Modifier`.

Currently shipped: `Dandelion`, `Candle`, `Pinwheel` (drives the Windmill exercise), `FloatBall`. The `when` in `BreathRigView` is exhaustive over the sealed `AnimationState` (Counting/Timed are no-op branches, handled by the router), so a new subclass fails to compile until it gets a branch.

**Adding an exercise animation:** create `ui/animation/<name>/<Name>.kt` exposing `@Composable fun <Name>(breath: Float, endTrigger: Int, modifier: Modifier = Modifier, ...)`, then add one branch in `BreathRigView.kt` mapping the matching `AnimationState` subclass to it. Map any stage-based end-of-breath signal into an `endTrigger` counter via `LaunchedEffect(state.stage)`. Full step-by-step + patterns to reuse: `docs/ANIMATIONS.md`.

**Avoid JVM-only APIs.** `Math.toDegrees` etc. won't compile on iOS — use `kotlin.math` only.

**No determinism by default.** Animations use `kotlin.random.Random` directly. If you need reproducibility for screenshot tests, plumb a seeded `Random` through the composable.

### Exercise icons (prebaked)

Exercises that have real animation art show it as their list/pre-start icon. The art is **prebaked to PNG** — not drawn live. Pipeline:

- **Source of truth:** each animation file exposes a static `*Icon` composable (`FloatBallIcon`, `PinwheelIcon`, `CandleIcon`, `DandelionIcon`) that reuses the file-private draw helpers to render just the subject (ball / pinwheel head / lit candle / seed head), no rig, no frame loop. `shared/.../ui/animation/ExerciseIcons.kt` is the registry (`ExerciseIcons` + `exerciseIconSlug(name)`), the single place that maps an exercise name → asset slug.
- **Baker:** a build-time-only `jvm("desktop")` target on `:shared` (one `actual`, `Time.desktop.kt`) hosts `tools/BakeIcons.kt`, which renders each registry entry to a 512×512 transparent PNG via `ImageComposeScene`. Run `./gradlew :shared:bakeExerciseIcons` after changing art.
- **Assets (committed):** Android `androidApp/.../res/drawable-nodpi/ic_exercise_<slug>.png`; iOS `iosApp/iosApp/Assets.xcassets/Exercise<Slug>.imageset/`. The iOS asset catalog sets `ASSETCATALOG_COMPILER_APPICON_NAME: ""` in `project.yml` (there is no app icon yet).
- **Display:** Android maps slug→`R.drawable` in `ui/ExerciseIconAsset.kt`; iOS maps slug→asset name via `exerciseIconAssetName(_:)` in `ExerciseView.swift`. Both fall back to the previous Material icon / SF Symbol when `exerciseIconSlug` returns null (Counting/Timed/MIE/patterns).

### Compose resources on iOS

`shared/build.gradle.kts` sets `packageOfResClass = "com.bluewinglabs.sensorapp.resources"`. The Xcode `postBuildScripts` step in `iosApp/project.yml` copies `shared/build/generated/compose/resourceGenerator/preparedResources/commonMain/composeResources` into the app bundle at `compose-resources/composeResources/com.bluewinglabs.sensorapp.resources/` — this path is what Compose Multiplatform's resource loader expects at runtime on iOS. Don't rename either side without changing the other.

### Spirometry (measurement mode, in progress)

Standalone measurement mode (spec: docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf) — deliberately NOT an `ExerciseType`. Three layers under `shared/.../spirometry/`: `capture/` (ring buffer over sensor-hub `timestampNs`, no computation), `store/` (`SpirometrySessionStore` persists raw attempt CSVs + versioned JSON metadata under `filesDir/spirometry/`), `analysis/` (pure, versioned via `SPIRO_ANALYSIS_VERSION`; runs on stored data only — FVC/FEV1/PEF/FEF25-75/FET/BEV, quality checks, session evaluation). Android dev entry point: Settings → Developer → Spirometry lab. Volume conversion uses the uncalibrated `DEFAULT_K_L_PER_HPA` until the Phase-4 calibration mode exists. Health data stays local (DSGVO Art. 9) — never sync it off-device. Phase 2 adds the guided session flow: `shared/.../spirometry/guided/` (sample-driven `GuidedAttemptMachine` + `GuidedSessionConductor`, prompt events as data, `PromptPolicy` switch pending E2) with the Android shell in `ui/spirometry/GuidedMeasurementScreen.kt` (TTS `PromptPlayer`, `SpiroSessionService`, keep-screen-on/immersive/pinning). Entry: Settings → Developer → Geführte Messung. The session is hands-free and open-circuit (design `docs/superpowers/specs/2026-11-29-open-circuit-flow-meter-design.md`): the box has a deliberate vent (τ ≈ 0.2 s), so it is a flow meter — volume = K·(∫p dt + τ·p), K in L/(hPa·s), analysis v7. Calm/deep breathing happens off the mouthpiece; an attempt is prepare (zero + announcement) → armed (start tone only after the platform reported the announcement as spoken, via `PromptEvent.Say.id` / `onSpeechFinished`) → forced exhale → forced inhale → recovery, with phases following the vent flow q = p + τ·dp/dt (`guided/VentFlow.kt`). The session box check measures the vent τ from the release drop. Sessions are listed and zip-exported under Settings → Developer → Messungen, and a developer litre factor (Settings → Developer) replaces the uncalibrated default. On-device checklist: `docs/SPIRO_DEVICE_TEST.md`. Results show a flow-volume curve per attempt (`analysis/FlowVolumeCurve.kt` → shared `ui/spirometry/FlowVolumeChart.kt`, re-derived from stored raw data via `GuidedAnalysis.storedCurve`); since v4 windowed volumes are rebased to the point of maximal inhalation.

### Persistence

Local files only — there is no network/sync dependency (Supabase and Ktor were removed; health data stays on-device per DSGVO Art. 9). Spirometry persists via `SpirometrySessionStore`; the unified exercise+measurement store is subsystem A (`docs/superpowers/specs/2026-09-29-unified-data-backbone-design.md`). Both `SensorViewModel`s currently hold exercise completion state in memory only.

## Versions & toolchain

`gradle/libs.versions.toml` is the single source of truth. Current pins: Kotlin 2.1.20, AGP 8.9.3, Compose Multiplatform 1.7.3, Coroutines 1.10.1, Koin 4.0.4. The version targets in the archived `docs/archive/IMPLEMENTATION_PLAN.md` (Kotlin 2.3.20, AGP 9.0.0) are aspirational — the catalog is what actually builds.
