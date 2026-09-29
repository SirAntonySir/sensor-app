# Unified Data Backbone (Subsystem A) — Design

*Approved in brainstorming 2026-09-29. First subsystem of the unified-app
roadmap (`docs/superpowers/specs/2026-09-29-unified-app-roadmap.md`). Gives
breathing exercises the same "record raw trace + metrics to a local store"
capability the spirometry mode already has, on a shared foundation — so
exercise data can be trended alongside measurements (subsystem E) and
re-analysed later, without disrupting the field-hardened spirometry store.*

## Decisions taken during brainstorming

- **Exercises persist raw trace + metrics** (not metrics-only): the full
  pressure curve as CSV plus metadata, enabling later re-analysis — the same
  strength spirometry already has.
- **Shared foundation, two stores:** common primitives (file IO, CSV, capture
  buffer, a base recording-metadata shape), but spirometry keeps its
  Session→Attempts structure and exercises get a sibling flat store. The
  unified history view (subsystem E) reads both. No change to the just-hardened
  spirometry store.
- **Scope is the data layer only.** No spirometry UX change, no animations, no
  calibration, no history/trends UI — those are B/C/D/E.

## Non-goals

- No spirometry code behaviour change (typealiases keep it compiling unchanged).
- No history/trends/analysis UI over exercise data (subsystem E).
- No exercise-metrics *analysis* library (the engines already produce the
  metrics we store; richer analysis is later).
- No iOS Swift wiring of the recorder this round (shared core is iOS-ready;
  Swift wiring is a follow-up, mirroring how the spirometry iOS screen was
  deferred).
- No Supabase / sync — local files only (DSGVO Art. 9).

## 1. Shared foundation

Four primitives currently living under `spirometry/` are generic in function,
only spiro-named. Promote them to a neutral package
`shared/src/commonMain/.../recording/`, and leave thin `typealias` in the
spirometry packages so the hardened spiro code compiles **unchanged**:

| Today (spirometry) | Neutral home (`recording/`) | Kind |
|---|---|---|
| `SpiroFileIo` | `SampleFileIo` | interface (platform file IO) |
| `SpiroCsv` | `PressureSampleCsv` | `timestamp_ns,pressure_hpa` codec |
| `SpiroSample` | `PressureSample` | `(timestampNs: Long, pressureHpa: Double)` |
| `SpiroCaptureBuffer` | `PressureRingBuffer` | in-memory ring buffer |

- The neutral types carry the real definitions; the spiro names become
  `typealias SpiroSample = PressureSample` etc. in their current packages.
  Existing imports (`...spirometry.capture.SpiroSample`, etc.) keep resolving.
- Platform impls move too: `AndroidSpiroFileIo` → `AndroidSampleFileIo`,
  `IosSpiroFileIo` → `IosSampleFileIo` (with `typealias` back-compat if any
  code names them directly; check DI). The Koin binding stays
  `single<SampleFileIo>`-shaped; the spiro store keeps receiving one.
- **Shared metadata base** — an interface both metadata types satisfy, so the
  future history layer can read either uniformly:

```kotlin
interface RecordingMeta {
    val startedAtEpochMs: Long   // wall clock — time of day matters (spiro §2)
    val sensorSource: String     // "barometer" | "mock"
    val deviceModel: String
    val appVersion: String
    val schemaVersion: Int       // bump to re-analyse stored recordings
}
```

`AttemptMeta` (spiro) gains `: RecordingMeta`: its four wall-clock/device
fields become `override val` (identical on disk), and it keeps
`analysisVersion` as its serialized field while satisfying the interface with a
**computed, non-serialized** `override val schemaVersion: Int get() =
analysisVersion`. So no spiro JSON changes on disk and no serializer change.
The exercise metadata (§2) implements `RecordingMeta` natively. This is the
only edit to the spiro data class — additive and behaviour-neutral, so
`:shared:allTests` still needs zero test edits.

Verification that this section is behaviour-neutral: `:shared:allTests` stays
green with zero test edits.

## 2. Exercise recording & store

An exercise is one continuous recording (no multi-attempt aggregate), so the
store is flatter than spirometry's.

**`ExerciseRecorder`** — `shared/src/commonMain/.../exercise/record/`:
- A `SensorSource` **decorator**, exactly like the existing
  `LoggingSensorSource`: forwards `pressureFlow` unchanged to the consumer
  (the engine's `BreathDetector`) and tees each reading into a
  `PressureRingBuffer` as a `PressureSample`. One collector on the underlying
  source — no double sensor registration.
- No computation on the capture path (same rule as spirometry §7).
- `fun snapshot(): List<PressureSample>` for persistence at exercise end.

**`ExerciseSessionStore(io: SampleFileIo)`** — `.../exercise/store/`:
- On-disk: `exercise-<epochMs>/recording.csv` (raw trace via
  `PressureSampleCsv`) + `session.json` (`ExerciseSessionMeta`).
- Public API, mirrored on the spiro store's shape:

```kotlin
class ExerciseSessionStore(private val io: SampleFileIo) {
    fun startSession(startedAtEpochMs: Long): ExerciseSessionMeta   // reserves the id/folder
    fun finishSession(sessionId: String, samples: List<PressureSample>, meta: ExerciseSessionMeta)
    fun sessions(): List<ExerciseSessionMeta>        // newest first
    fun session(sessionId: String): ExerciseSessionMeta?
    fun recordingSamples(sessionId: String): List<PressureSample>
    fun recordingCsvPath(sessionId: String): String  // for share/export
    fun delete(sessionId: String)
}
```

**`ExerciseSessionMeta`** — `@Serializable`, implements `RecordingMeta`;
nothing invented, exactly what the engines already emit:

```kotlin
@Serializable
data class ExerciseSessionMeta(
    val id: String,                    // "exercise-<epochMs>"
    override val startedAtEpochMs: Long,
    val endedAtEpochMs: Long = startedAtEpochMs,
    override val sensorSource: String,
    override val deviceModel: String,
    override val appVersion: String,
    override val schemaVersion: Int,
    val exerciseName: String,          // e.g. "Candle"
    val unitId: Int,
    // ExerciseResultData, verbatim (engine/ExerciseEngine.kt):
    val success: Boolean,
    val capacity: Double? = null,
    val inhale: Double? = null,
    val exhale: Double? = null,
    val breathCount: Int? = null,
    val timeInGreenMs: Long? = null,
) : RecordingMeta
```

`startSession` writes the folder + a provisional `session.json`;
`finishSession` writes `recording.csv` and the final meta (with the
`ExerciseResultData` fields + `endedAtEpochMs`). Rejected/abandoned exercises
are persisted too (a `success=false` record is still data) — same principle as
spirometry persisting rejected attempts.

`SPIRO_ANALYSIS_VERSION`'s exercise counterpart: a `const val
EXERCISE_SCHEMA_VERSION = 1` in the exercise store package, stamped into
`schemaVersion`.

## 3. Wiring into the existing exercise flow

- **Android:** where the exercise obtains its `SensorSource` (via
  `SensorSourceProvider`, in `ExerciseScreen`/its setup), wrap it:
  `ExerciseRecorder(source)`. The engine consumes the decorator as today. When
  `engine.state` becomes `ExerciseState.Complete(result)`, call
  `store.finishSession(id, recorder.snapshot(), meta)` where `meta` is built
  from `result.result` (the `ExerciseResultData`) plus `Build.MANUFACTURER/
  MODEL`, `BuildConfig.VERSION_NAME`, the sensor-source label, and
  `EXERCISE_SCHEMA_VERSION`. `startSession` is called when the exercise goes
  `Active`.
- **DI:** add to `androidSensorModule` (Koin), mirroring the spiro store:
  `single { ExerciseSessionStore(AndroidSampleFileIo(File(androidContext().filesDir, "exercises"))) }`.
- **`SensorViewModel`:** keeps its in-memory completion counts (unchanged UI);
  the store write is additive, done from the screen on completion. (Moving
  completion counts onto the store is subsystem E, not now.)
- **iOS:** `ExerciseRecorder` + `ExerciseSessionStore` are commonMain and
  iOS-ready via `IosSampleFileIo`; the Swift-side wiring in `ExerciseView`
  is a documented follow-up, not in this round.

No engine or animation code changes.

## 4. Testing, compatibility, scope boundary

- **commonTest:** `ExerciseSessionStore` round-trip against an in-file
  `FakeSampleFileIo` (same pattern as `SpirometrySessionStoreTest`);
  `ExerciseSessionMeta` serialization incl. unknown-key tolerance;
  `ExerciseRecorder` decorator test (forwards every reading to the consumer AND
  buffers it — assert both the passthrough count and the snapshot). The ring
  buffer is already covered.
- **Spirometry stays green:** the typealias promotion is compile-only
  redirection — the ~340 existing tests run unchanged. Full sweep:
  `:shared:allTests :androidApp:assembleDebug :shared:linkDebugFrameworkIosSimulatorArm64`.
- **No migration:** the exercise store is new; on-disk spirometry data is
  untouched (its JSON keys don't change — `schemaVersion` maps onto the
  existing `analysisVersion`). All local file IO, no network (DSGVO).
- **Done when:** completing a breathing exercise on Android leaves an
  `exercise-<ms>/` folder with `recording.csv` + `session.json` on disk, and
  `ExerciseSessionStore.sessions()` loads it back with the correct metrics.

## Dependencies & follow-ups

- Subsystem B/C consume this store (measurement + exercise share the animation
  feedback; the spiro UX realignment sits on top).
- Subsystem E builds the unified history/trends over both stores via the
  shared `RecordingMeta`.
- iOS exercise-recorder wiring is the first follow-up after this lands.
