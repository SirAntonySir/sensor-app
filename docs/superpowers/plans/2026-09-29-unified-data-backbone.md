# Unified Data Backbone (Subsystem A) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give breathing exercises the same "record raw pressure trace + metrics to a local store" capability the spirometry mode has, on a shared foundation, without changing any spirometry behaviour.

**Architecture:** Promote spirometry's four generic capture/store primitives into a neutral `recording/` package and leave `typealias` behind so the field-hardened spirometry code compiles unchanged. Add a shared `RecordingMeta` base, an `ExerciseRecorder` (a `SensorSource` decorator that buffers the raw trace), and a flat `ExerciseSessionStore`. Wire recording into the Android exercise flow; the shared core is iOS-ready and the Swift wiring is a follow-up.

**Tech Stack:** Kotlin Multiplatform (Kotlin 2.1.20), kotlinx-serialization-json, Koin DI (Android), JUnit/kotlin.test in commonTest.

**Spec:** `docs/superpowers/specs/2026-09-29-unified-data-backbone-design.md` (part of `docs/superpowers/specs/2026-09-29-unified-app-roadmap.md`).

## Global Constraints

- Kotlin 2.1.20 / Compose MP 1.7.3 / JDK 21 / Android minSdk 26, compileSdk 36 — do not bump.
- `kotlin.math` only in commonMain; no JVM-only APIs (must compile for iOS and the desktop JVM icon-baker target).
- **No new `expect`/`actual`** — `:shared` has a build-time `jvm("desktop")` target that would need actuals. Plain interfaces + platform classes only (the `SampleFileIo`/`SpiroFileIo` pattern).
- **No spirometry behaviour change.** The typealias promotion is compile-only redirection; the one spiro data-class edit (AttemptMeta implements RecordingMeta) is additive and must not change on-disk JSON. `:shared:allTests` stays green with **zero edits to existing tests**.
- Capture path does no computation (spirometry spec §7) — the recorder only buffers.
- Rejected/abandoned exercises are persisted too (a `success=false` record is still data).
- Health data local-only (DSGVO Art. 9): nothing here touches Supabase or the network.
- Neutral primitive names are exactly: `PressureSample`, `PressureRingBuffer`, `PressureSampleCsv`, `SampleFileIo`; the base is `RecordingMeta`; the exercise types are `ExerciseRecorder`, `ExerciseSessionStore`, `ExerciseSessionMeta`, `EXERCISE_SCHEMA_VERSION`.
- Commit messages end with:
  `Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>`

## Review Focus

Spec-implied failure modes; each line's test is pinned to the owning task:

1. **Spirometry on-disk data must still decode** after AttemptMeta implements RecordingMeta — no serialized-key change (Task 2 asserts JSON identity; existing `AttemptMetaCompatTest` stays green).
2. **Empty / very short exercise recording** (user quits immediately): the store round-trips an empty and a 1-sample recording without crashing (Task 3).
3. **Corrupt / legacy exercise `session.json`** must not crash discovery — `sessions()` skips it (Task 3).
4. **The recorder must not drop or duplicate readings** and must not double-register the sensor — every reading reaches the consumer exactly once AND is buffered (Task 4).
5. **finishSession id/metadata mismatch** — the persisted `session.json` carries the same id as its folder and the final metrics, not the provisional placeholder (Task 3 + Task 5 wiring).

## Out of scope — later subsystems

- Spirometry UX change, animations as feedback (B/C), calibration (D), unified history/trends/navigation (E).
- Exercise-metrics analysis library (engines already emit the metrics we store).
- iOS Swift wiring of the recorder (shared core is iOS-ready; first follow-up after this lands).

---

### Task 1: Neutral recording primitives + typealias promotion

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/recording/PressureSample.kt`
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/recording/PressureSampleCsv.kt`
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/recording/SampleFileIo.kt`
- Create: `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/recording/AndroidSampleFileIo.kt`
- Create: `shared/src/iosMain/kotlin/com/bluewinglabs/sensorapp/recording/IosSampleFileIo.kt`
- Modify (replace body with typealias): `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/capture/SpiroCapture.kt`
- Modify (replace body with typealias): `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpiroCsv.kt`
- Modify (replace body with typealias): `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpiroFileIo.kt`
- Modify (replace body with typealias): `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/AndroidSpiroFileIo.kt`
- Modify (replace body with typealias): `shared/src/iosMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/IosSpiroFileIo.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/recording/RecordingPrimitivesTest.kt`

**Interfaces:**
- Produces: `data class PressureSample(val timestampNs: Long, val pressureHpa: Double)`; `class PressureRingBuffer(capacity: Int = 16_384)` with `add`, `snapshot(): List<PressureSample>`, `clear()`, `val size: Int`; `object PressureSampleCsv { const val HEADER; fun encode(List<PressureSample>): String; fun decode(String): List<PressureSample> }`; `interface SampleFileIo` (writeText/readText/list/delete/absolutePath); `class AndroidSampleFileIo(baseDir: File)`, `class IosSampleFileIo(baseDir: String)`. Old names remain valid via typealias: `SpiroSample`, `SpiroCaptureBuffer`, `SpiroCsv`, `SpiroFileIo`, `AndroidSpiroFileIo`, `IosSpiroFileIo`.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.recording

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals

class RecordingPrimitivesTest {
    private val samples = listOf(
        PressureSample(1_000_000L, 1013.25),
        PressureSample(21_000_000L, 1013.5),
    )

    @Test
    fun csvRoundTrips() {
        assertEquals(samples, PressureSampleCsv.decode(PressureSampleCsv.encode(samples)))
    }

    @Test
    fun csvHeaderUnchanged() {
        assertEquals("timestamp_ns,pressure_hpa", PressureSampleCsv.HEADER)
    }

    @Test
    fun ringBufferDropsOldestWhenFull() {
        val buf = PressureRingBuffer(capacity = 3)
        (1..5).forEach { buf.add(PressureSample(it.toLong(), 1000.0)) }
        assertEquals(listOf(3L, 4L, 5L), buf.snapshot().map { it.timestampNs })
        assertEquals(3, buf.size)
    }

    @Test
    fun spiroTypealiasStillResolves() {
        // The old spiro name must be the same type as the neutral one.
        val s: PressureSample = SpiroSample(1L, 1000.0)
        assertEquals(1L, s.timestampNs)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.recording.RecordingPrimitivesTest`
Expected: FAIL — `recording` package doesn't exist.

- [ ] **Step 3: Create the neutral primitives**

`recording/PressureSample.kt`:

```kotlin
package com.bluewinglabs.sensorapp.recording

/** One raw pressure sample. Sensor-hub timestamp; no computation at capture time. */
data class PressureSample(val timestampNs: Long, val pressureHpa: Double)

/** In-memory ring buffer for the capture layer. ~16k samples ≈ 5.5 min at 50 Hz. */
class PressureRingBuffer(private val capacity: Int = DEFAULT_CAPACITY) {
    private val buffer = ArrayDeque<PressureSample>(capacity)
    val size: Int get() = buffer.size

    fun add(sample: PressureSample) {
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(sample)
    }

    fun snapshot(): List<PressureSample> = buffer.toList()
    fun clear() = buffer.clear()

    companion object { const val DEFAULT_CAPACITY = 16_384 }
}
```

`recording/PressureSampleCsv.kt`:

```kotlin
package com.bluewinglabs.sensorapp.recording

object PressureSampleCsv {
    const val HEADER = "timestamp_ns,pressure_hpa"

    fun encode(samples: List<PressureSample>): String = buildString {
        append(HEADER).append('\n')
        samples.forEach { append(it.timestampNs).append(',').append(it.pressureHpa).append('\n') }
    }

    fun decode(text: String): List<PressureSample> =
        text.lineSequence()
            .drop(1)
            .filter { it.isNotBlank() }
            .map { line ->
                val comma = line.indexOf(',')
                PressureSample(
                    timestampNs = line.substring(0, comma).trim().toLong(),
                    pressureHpa = line.substring(comma + 1).trim().toDouble(),
                )
            }
            .toList()
}
```

`recording/SampleFileIo.kt`:

```kotlin
package com.bluewinglabs.sensorapp.recording

/**
 * Platform-independent file I/O seam for local recording storage.
 *
 * All paths are relative to a platform-specific base directory injected at
 * construction. Plain interface (not expect/actual) so the desktop JVM target
 * needs no implementation.
 */
interface SampleFileIo {
    /** Write [text] to [relativePath], creating parent directories as needed. */
    fun writeText(relativePath: String, text: String)

    /** Read [relativePath] as a string, or null if the file does not exist. */
    fun readText(relativePath: String): String?

    /** List the immediate children of [relativeDir] by name; empty list if missing. */
    fun list(relativeDir: String): List<String>

    /** Delete [relativePath] recursively; no-op if missing. */
    fun delete(relativePath: String)

    /** Return the absolute filesystem path for [relativePath]. */
    fun absolutePath(relativePath: String): String
}
```

`recording/AndroidSampleFileIo.kt` (androidMain — copy the current `AndroidSpiroFileIo` body verbatim, only the class name and interface change):

```kotlin
package com.bluewinglabs.sensorapp.recording

import java.io.File

/** Android (JVM) [SampleFileIo] backed by [java.io.File]. */
class AndroidSampleFileIo(private val baseDir: File) : SampleFileIo {
    override fun writeText(relativePath: String, text: String) {
        val f = File(baseDir, relativePath)
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    override fun readText(relativePath: String): String? =
        File(baseDir, relativePath).takeIf { it.isFile }?.readText()

    override fun list(relativeDir: String): List<String> =
        File(baseDir, relativeDir).listFiles()?.map { it.name } ?: emptyList()

    override fun delete(relativePath: String) {
        File(baseDir, relativePath).deleteRecursively()
    }

    override fun absolutePath(relativePath: String): String =
        File(baseDir, relativePath).absolutePath
}
```

`recording/IosSampleFileIo.kt` (iosMain — copy the CURRENT body of `shared/src/iosMain/.../spirometry/store/IosSpiroFileIo.kt` verbatim, changing only `class IosSpiroFileIo` → `class IosSampleFileIo` and the implemented interface `SpiroFileIo` → `SampleFileIo`; keep every `@OptIn`, import, and POSIX/NSFileManager call exactly as it is).

- [ ] **Step 4: Convert the old files to typealiases**

`spirometry/capture/SpiroCapture.kt` — replace the whole file with:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.capture

import com.bluewinglabs.sensorapp.recording.PressureRingBuffer
import com.bluewinglabs.sensorapp.recording.PressureSample

/** Spirometry names retained for source compatibility; defined in `recording/`. */
typealias SpiroSample = PressureSample
typealias SpiroCaptureBuffer = PressureRingBuffer
```

`spirometry/store/SpiroCsv.kt` — replace the whole file with:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.recording.PressureSampleCsv

typealias SpiroCsv = PressureSampleCsv
```

`spirometry/store/SpiroFileIo.kt` — replace the whole file with:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.recording.SampleFileIo

typealias SpiroFileIo = SampleFileIo
```

`spirometry/store/AndroidSpiroFileIo.kt` (androidMain) — replace with:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.recording.AndroidSampleFileIo

typealias AndroidSpiroFileIo = AndroidSampleFileIo
```

`spirometry/store/IosSpiroFileIo.kt` (iosMain) — replace with:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.recording.IosSampleFileIo

typealias IosSpiroFileIo = IosSampleFileIo
```

- [ ] **Step 5: Run the new test + the full shared suite**

Run: `./gradlew :shared:testDebugUnitTest`
Expected: PASS — the new `RecordingPrimitivesTest` is green AND every existing spirometry test (SpiroCsvTest, SpiroCaptureBufferTest, SpirometrySessionStoreTest, the guided suite, etc.) still passes unchanged through the typealiases.

- [ ] **Step 6: Link iOS to prove the iosMain rename compiles**

Run: `./gradlew :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: BUILD SUCCESSFUL (the `IosSampleFileIo` move + typealias compiles for Kotlin/Native).

- [ ] **Step 7: Commit**

```bash
git add shared
git commit -m "refactor(recording): promote capture/store primitives to a neutral package

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 2: RecordingMeta base + AttemptMeta implements it

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/recording/RecordingMeta.kt`
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStore.kt` (the `AttemptMeta` data class only)
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/recording/RecordingMetaTest.kt`

**Interfaces:**
- Consumes: nothing new.
- Produces: `interface RecordingMeta { val startedAtEpochMs: Long; val sensorSource: String; val deviceModel: String; val appVersion: String; val schemaVersion: Int }`. `AttemptMeta : RecordingMeta` with `schemaVersion` computed from `analysisVersion` (not serialized).

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.recording

import com.bluewinglabs.sensorapp.spirometry.store.AttemptMeta
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RecordingMetaTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun attemptMetaIsARecordingMeta() {
        val m = AttemptMeta(
            index = 0, startedAtEpochMs = 5L, sensorSource = "barometer",
            deviceModel = "d", appVersion = "v", analysisVersion = 3,
        )
        val rm: RecordingMeta = m
        assertEquals(5L, rm.startedAtEpochMs)
        assertEquals("barometer", rm.sensorSource)
        assertEquals(3, rm.schemaVersion) // maps onto analysisVersion
    }

    @Test
    fun schemaVersionIsNotSerialized() {
        val m = AttemptMeta(
            index = 0, startedAtEpochMs = 5L, sensorSource = "barometer",
            deviceModel = "d", appVersion = "v", analysisVersion = 3,
        )
        val encoded = json.encodeToString(AttemptMeta.serializer(), m)
        // The on-disk JSON must be unchanged — no "schemaVersion" key.
        assertFalse("schemaVersion" in encoded, "schemaVersion must not be serialized: $encoded")
        assertEquals(m, json.decodeFromString(AttemptMeta.serializer(), encoded))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.recording.RecordingMetaTest`
Expected: FAIL — `RecordingMeta` doesn't exist / `AttemptMeta` isn't a `RecordingMeta`.

- [ ] **Step 3: Create the interface**

`recording/RecordingMeta.kt`:

```kotlin
package com.bluewinglabs.sensorapp.recording

/**
 * Fields common to every stored recording (a spirometry attempt or an
 * exercise session), so a future history view can read either uniformly.
 */
interface RecordingMeta {
    val startedAtEpochMs: Long   // wall clock — time of day matters
    val sensorSource: String     // "barometer" | "mock"
    val deviceModel: String
    val appVersion: String
    val schemaVersion: Int       // bump to re-analyse stored recordings
}
```

- [ ] **Step 4: Make AttemptMeta implement it**

In `SpirometrySessionStore.kt`, add the import `import com.bluewinglabs.sensorapp.recording.RecordingMeta`, mark the four shared fields `override`, add the interface, and add the computed `schemaVersion`. The data class becomes:

```kotlin
@Serializable
data class AttemptMeta(
    val index: Int,
    override val startedAtEpochMs: Long,   // wall clock — spec §2 requires time of day
    override val sensorSource: String,     // "barometer" | "mock"
    override val deviceModel: String,
    override val appVersion: String,
    val analysisVersion: Int,
    val calibrationId: String? = null,
    val calibrationLPerHpa: Double? = null,
    val baselinePressureHpa: Double? = null,  // doubles as ambient pressure (spec §2 Umgebung)
    val temperatureC: Double? = null,          // not measurable on-device yet; spec §10 open point
    val guided: Boolean = false,               // recorded via the Phase 2 guided flow
    val exhaleStartNs: Long? = null,           // live-detected manoeuvre window (analysis hint only)
    val exhaleEndNs: Long? = null,
) : RecordingMeta {
    override val schemaVersion: Int get() = analysisVersion  // computed, not serialized
}
```

- [ ] **Step 5: Run the store suite (regression) + the new test**

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.store.*" --tests com.bluewinglabs.sensorapp.recording.RecordingMetaTest`
Expected: PASS — `AttemptMetaCompatTest` (legacy JSON decode + round-trip) still green, new test green.

- [ ] **Step 6: Commit**

```bash
git add shared
git commit -m "feat(recording): RecordingMeta base, AttemptMeta implements it (JSON unchanged)

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 3: ExerciseSessionMeta + ExerciseSessionStore

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/exercise/store/ExerciseSessionStore.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/exercise/store/ExerciseSessionStoreTest.kt`

**Interfaces:**
- Consumes: `PressureSample`, `PressureSampleCsv`, `SampleFileIo`, `RecordingMeta` (Tasks 1-2).
- Produces:

```kotlin
const val EXERCISE_SCHEMA_VERSION = 1

@Serializable
data class ExerciseSessionMeta(
    val id: String, override val startedAtEpochMs: Long, val endedAtEpochMs: Long = startedAtEpochMs,
    override val sensorSource: String, override val deviceModel: String, override val appVersion: String,
    override val schemaVersion: Int, val exerciseName: String, val unitId: Int,
    val success: Boolean, val capacity: Double? = null, val inhale: Double? = null,
    val exhale: Double? = null, val breathCount: Int? = null, val timeInGreenMs: Long? = null,
) : RecordingMeta

class ExerciseSessionStore(io: SampleFileIo) {
    fun startSession(startedAtEpochMs: Long, exerciseName: String, unitId: Int,
                     sensorSource: String, deviceModel: String, appVersion: String): ExerciseSessionMeta
    fun finishSession(meta: ExerciseSessionMeta, samples: List<PressureSample>)
    fun sessions(): List<ExerciseSessionMeta>
    fun session(sessionId: String): ExerciseSessionMeta?
    fun recordingSamples(sessionId: String): List<PressureSample>
    fun recordingCsvPath(sessionId: String): String
    fun delete(sessionId: String)
}
```

- [ ] **Step 1: Write the failing test** (in-file `FakeSampleFileIo`, mirroring `SpirometrySessionStoreTest`)

```kotlin
package com.bluewinglabs.sensorapp.exercise.store

import com.bluewinglabs.sensorapp.recording.PressureSample
import com.bluewinglabs.sensorapp.recording.SampleFileIo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeSampleFileIo : SampleFileIo {
    val files = mutableMapOf<String, String>()
    override fun writeText(relativePath: String, text: String) { files[relativePath] = text }
    override fun readText(relativePath: String): String? = files[relativePath]
    override fun list(relativeDir: String): List<String> =
        if (relativeDir.isEmpty()) files.keys.map { it.substringBefore('/') }.distinct()
        else files.keys.filter { it.startsWith("$relativeDir/") }
            .map { it.removePrefix("$relativeDir/").substringBefore('/') }.distinct()
    override fun delete(relativePath: String) {
        files.keys.filter { it == relativePath || it.startsWith("$relativePath/") }
            .toList().forEach { files.remove(it) }
    }
    override fun absolutePath(relativePath: String): String = "/fake/$relativePath"
}

class ExerciseSessionStoreTest {
    private val samples = listOf(PressureSample(1L, 1000.0), PressureSample(2L, 1000.5))

    private fun store(io: SampleFileIo = FakeSampleFileIo()) = ExerciseSessionStore(io)

    @Test
    fun roundTripsRecordingAndMetrics() {
        val io = FakeSampleFileIo()
        val s = store(io)
        val started = s.startSession(1000L, "Candle", 2, "mock", "test", "dev")
        assertEquals("exercise-1000", started.id)
        s.finishSession(
            started.copy(endedAtEpochMs = 1009L, success = true, capacity = 3.2, breathCount = 5),
            samples,
        )
        val loaded = assertNotNull(s.session("exercise-1000"))
        assertEquals(true, loaded.success)
        assertEquals(3.2, loaded.capacity)
        assertEquals(5, loaded.breathCount)
        assertEquals("Candle", loaded.exerciseName)
        assertEquals(EXERCISE_SCHEMA_VERSION, loaded.schemaVersion)
        assertEquals(samples, s.recordingSamples("exercise-1000"))
        assertTrue("exercise-1000/recording.csv" in io.files)
    }

    @Test
    fun sessionsAreNewestFirst() {
        val s = store()
        s.startSession(1000L, "Candle", 1, "mock", "d", "v")
        s.startSession(2000L, "Windmill", 1, "mock", "d", "v")
        assertEquals(listOf("exercise-2000", "exercise-1000"), s.sessions().map { it.id })
    }

    @Test
    fun emptyAndSingleSampleRecordingsRoundTrip() {
        val s = store()
        s.startSession(1000L, "Candle", 1, "mock", "d", "v").let {
            s.finishSession(it.copy(success = false), emptyList())
        }
        assertEquals(emptyList(), s.recordingSamples("exercise-1000"))
        s.startSession(2000L, "Candle", 1, "mock", "d", "v").let {
            s.finishSession(it.copy(success = true), listOf(PressureSample(9L, 1000.0)))
        }
        assertEquals(1, s.recordingSamples("exercise-2000").size)
    }

    @Test
    fun corruptSessionJsonIsSkipped() {
        val io = FakeSampleFileIo()
        val s = store(io)
        s.startSession(1000L, "Candle", 1, "mock", "d", "v")
        io.files["exercise-2000/session.json"] = "{ not valid json"
        assertEquals(listOf("exercise-1000"), s.sessions().map { it.id })
        assertNull(s.session("exercise-2000"))
    }

    @Test
    fun deleteRemovesSession() {
        val s = store()
        val started = s.startSession(1000L, "Candle", 1, "mock", "d", "v")
        s.finishSession(started, samples)
        s.delete("exercise-1000")
        assertNull(s.session("exercise-1000"))
        assertEquals(emptyList(), s.sessions())
    }
}
```

(Needed import: `kotlin.test.assertNotNull`.)

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.exercise.store.ExerciseSessionStoreTest`
Expected: FAIL — classes don't exist.

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.exercise.store

import com.bluewinglabs.sensorapp.recording.PressureSample
import com.bluewinglabs.sensorapp.recording.PressureSampleCsv
import com.bluewinglabs.sensorapp.recording.RecordingMeta
import com.bluewinglabs.sensorapp.recording.SampleFileIo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val EXERCISE_SCHEMA_VERSION = 1

/** One completed breathing exercise: raw trace + the metrics the engine emitted. */
@Serializable
data class ExerciseSessionMeta(
    val id: String,                          // "exercise-<epochMs>"
    override val startedAtEpochMs: Long,
    val endedAtEpochMs: Long = startedAtEpochMs,
    override val sensorSource: String,       // "barometer" | "mock"
    override val deviceModel: String,
    override val appVersion: String,
    override val schemaVersion: Int,
    val exerciseName: String,
    val unitId: Int,
    // ExerciseResultData, verbatim (engine/ExerciseEngine.kt):
    val success: Boolean,
    val capacity: Double? = null,
    val inhale: Double? = null,
    val exhale: Double? = null,
    val breathCount: Int? = null,
    val timeInGreenMs: Long? = null,
) : RecordingMeta

/**
 * Flat per-exercise store on the shared [SampleFileIo]. One folder per run:
 * `exercise-<ms>/recording.csv` + `session.json`. Mirrors SpirometrySessionStore.
 */
class ExerciseSessionStore(private val io: SampleFileIo) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Reserve the id and write a provisional session.json (survives a mid-exercise crash). */
    fun startSession(
        startedAtEpochMs: Long,
        exerciseName: String,
        unitId: Int,
        sensorSource: String,
        deviceModel: String,
        appVersion: String,
    ): ExerciseSessionMeta {
        val meta = ExerciseSessionMeta(
            id = "exercise-$startedAtEpochMs",
            startedAtEpochMs = startedAtEpochMs,
            sensorSource = sensorSource,
            deviceModel = deviceModel,
            appVersion = appVersion,
            schemaVersion = EXERCISE_SCHEMA_VERSION,
            exerciseName = exerciseName,
            unitId = unitId,
            success = false,
        )
        write(meta)
        return meta
    }

    /** Persist the raw trace and the final metrics. [meta].id must match its folder. */
    fun finishSession(meta: ExerciseSessionMeta, samples: List<PressureSample>) {
        io.writeText("${meta.id}/recording.csv", PressureSampleCsv.encode(samples))
        write(meta)
    }

    fun sessions(): List<ExerciseSessionMeta> =
        io.list("").filter { it.startsWith("exercise-") }
            .mapNotNull { session(it) }
            .sortedByDescending { it.startedAtEpochMs }

    fun session(sessionId: String): ExerciseSessionMeta? =
        io.readText("$sessionId/session.json")?.let {
            runCatching { json.decodeFromString(ExerciseSessionMeta.serializer(), it) }.getOrNull()
        }

    fun recordingSamples(sessionId: String): List<PressureSample> =
        io.readText("$sessionId/recording.csv")?.let(PressureSampleCsv::decode) ?: emptyList()

    fun recordingCsvPath(sessionId: String): String =
        io.absolutePath("$sessionId/recording.csv")

    fun delete(sessionId: String) = io.delete(sessionId)

    private fun write(meta: ExerciseSessionMeta) {
        io.writeText("${meta.id}/session.json", json.encodeToString(ExerciseSessionMeta.serializer(), meta))
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.exercise.store.ExerciseSessionStoreTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared
git commit -m "feat(exercise): session store persisting raw trace + engine metrics

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 4: ExerciseRecorder (SensorSource decorator)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/exercise/record/ExerciseRecorder.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/exercise/record/ExerciseRecorderTest.kt`

**Interfaces:**
- Consumes: `SensorSource`, `PressureReading` (`sensor/SensorSource.kt`), `PressureRingBuffer`, `PressureSample`.
- Produces: `class ExerciseRecorder(delegate: SensorSource, buffer: PressureRingBuffer = PressureRingBuffer()) : SensorSource` with `snapshot(): List<PressureSample>`. Consumed by Task 5.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.exercise.record

import com.bluewinglabs.sensorapp.sensor.PressureReading
import com.bluewinglabs.sensorapp.sensor.SensorSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

private class FakeSource(private val readings: List<PressureReading>) : SensorSource {
    var started = false
    var stopped = false
    override val pressureFlow: Flow<PressureReading> = flowOf(*readings.toTypedArray())
    override fun start() { started = true }
    override fun stop() { stopped = true }
}

class ExerciseRecorderTest {
    private val readings = listOf(
        PressureReading(1000.0, 1L, 1_000_000L),
        PressureReading(1001.0, 2L, 2_000_000L),
        PressureReading(1002.0, 3L, 3_000_000L),
    )

    @Test
    fun forwardsEveryReadingAndBuffersIt() = runTest {
        val fake = FakeSource(readings)
        val rec = ExerciseRecorder(fake)
        // Consumer sees every reading exactly once...
        val seen = rec.pressureFlow.toList()
        assertEquals(readings, seen)
        // ...and the same readings are buffered as samples (ts_ns + pressure).
        assertEquals(
            readings.map { it.timestampNs to it.pressure },
            rec.snapshot().map { it.timestampNs to it.pressureHpa },
        )
    }

    @Test
    fun startAndStopDelegate() {
        val fake = FakeSource(emptyList())
        val rec = ExerciseRecorder(fake)
        rec.start(); rec.stop()
        assertEquals(true, fake.started)
        assertEquals(true, fake.stopped)
    }

    @Test
    fun snapshotIsEmptyBeforeCollection() {
        val rec = ExerciseRecorder(FakeSource(readings))
        assertEquals(emptyList(), rec.snapshot())  // buffering happens on collection only
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.exercise.record.ExerciseRecorderTest`
Expected: FAIL — class doesn't exist.

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.exercise.record

import com.bluewinglabs.sensorapp.recording.PressureRingBuffer
import com.bluewinglabs.sensorapp.recording.PressureSample
import com.bluewinglabs.sensorapp.sensor.PressureReading
import com.bluewinglabs.sensorapp.sensor.SensorSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/**
 * [SensorSource] decorator that tees every reading into a [PressureRingBuffer]
 * as it flows to the consumer (the engine's BreathDetector), mirroring
 * LoggingSensorSource. Buffering happens on collection, so only readings that
 * actually drive the exercise are recorded. No computation on the capture path.
 */
class ExerciseRecorder(
    private val delegate: SensorSource,
    private val buffer: PressureRingBuffer = PressureRingBuffer(),
) : SensorSource {

    override val pressureFlow: Flow<PressureReading> =
        delegate.pressureFlow.onEach { buffer.add(PressureSample(it.timestampNs, it.pressure)) }

    override fun start() = delegate.start()
    override fun stop() = delegate.stop()

    fun snapshot(): List<PressureSample> = buffer.snapshot()
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.exercise.record.ExerciseRecorderTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared
git commit -m "feat(exercise): ExerciseRecorder decorator buffering the raw trace

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 5: Android wiring — record on every exercise run

**Files:**
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/di/SensorModule.kt` (add the store binding)
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/exercise/ExerciseScreen.kt` (the `ExerciseRunner` composable)

**Interfaces:**
- Consumes: `ExerciseSessionStore`, `ExerciseRecorder`, `EXERCISE_SCHEMA_VERSION` (Tasks 3-4), the existing `SensorSourceProvider`, `LoggingSensorSource`, `ExerciseState`.

- [ ] **Step 1: Add the Koin binding**

In `SensorModule.kt`, add the import `import com.bluewinglabs.sensorapp.exercise.store.ExerciseSessionStore` and, alongside the existing `SpirometrySessionStore` single, add:

```kotlin
    single { ExerciseSessionStore(AndroidSampleFileIo(File(androidContext().filesDir, "exercises"))) }
```

(Import `com.bluewinglabs.sensorapp.recording.AndroidSampleFileIo`. The existing `SpirometrySessionStore` single keeps using `AndroidSpiroFileIo`, now a typealias for the same class — leave it as is.)

- [ ] **Step 2: Wire the recorder into `ExerciseRunner`**

`ExerciseScreen.kt` currently builds the source as (around line 71-72):

```kotlin
val label = if (!forceMock && provider.barometerAvailable) "barometer" else "mock"
val source = remember { LoggingSensorSource(provider.create(forceMock), logger, label, exerciseName) }
```

Wrap it in an `ExerciseRecorder`, inject the store, and record the session. Replace that source construction and the completion effect so the runner:

```kotlin
// near the other koinInject/remember declarations in ExerciseRunner:
val exerciseStore = koinInject<ExerciseSessionStore>()
val recorder = remember {
    ExerciseRecorder(LoggingSensorSource(provider.create(forceMock), logger, label, exerciseName))
}
// use `recorder` wherever `source` was passed to the engine/BreathDetector.
var sessionMeta by remember { mutableStateOf<ExerciseSessionMeta?>(null) }

// when the exercise becomes Active (engine.start()), open the session:
LaunchedEffect(Unit) {
    sessionMeta = exerciseStore.startSession(
        startedAtEpochMs = System.currentTimeMillis(),
        exerciseName = exerciseName,
        unitId = unitId,
        sensorSource = label,
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        appVersion = BuildConfig.VERSION_NAME ?: "dev",
    )
}
```

In the existing `LaunchedEffect(engineState)` that handles `ExerciseState.Complete`, persist before recording the in-memory completion:

```kotlin
LaunchedEffect(engineState) {
    val state = engineState
    if (state is ExerciseState.Complete) {
        sessionMeta?.let { started ->
            val r = state.result
            exerciseStore.finishSession(
                started.copy(
                    endedAtEpochMs = System.currentTimeMillis(),
                    success = r.success,
                    capacity = r.capacity,
                    inhale = r.inhale,
                    exhale = r.exhale,
                    breathCount = r.breathCount,
                    timeInGreenMs = r.timeInGreenMs,
                ),
                recorder.snapshot(),
            )
        }
        viewModel.recordCompletion(exerciseName, unitId)   // unchanged in-memory count
        screenPhase = ScreenPhase.Complete
    }
}
```

Add the imports: `com.bluewinglabs.sensorapp.exercise.record.ExerciseRecorder`, `com.bluewinglabs.sensorapp.exercise.store.ExerciseSessionStore`, `com.bluewinglabs.sensorapp.exercise.store.ExerciseSessionMeta`, `android.os.Build`, `com.bluewinglabs.sensorapp.BuildConfig`. Keep every other line of `ExerciseRunner` (the engine, animation, countdown, dispose) exactly as it is; only the source variable is now `recorder` and the two effects above are added/extended.

- [ ] **Step 3: Build + install**

Run: `./gradlew :androidApp:installDebug`
Expected: BUILD SUCCESSFUL. Manual check (emulator with the DEBUG simulated sensor, or device): run any breathing exercise to its Complete overlay, then confirm a folder was written:

```bash
adb shell run-as com.bluewinglabs.sensorapp ls files/exercises
# expect: exercise-<epochMs>
adb shell run-as com.bluewinglabs.sensorapp cat files/exercises/exercise-*/session.json
# expect: exerciseName, success, and metric fields populated
```

- [ ] **Step 4: Commit**

```bash
git add androidApp/src
git commit -m "feat(exercise): record every exercise run to the session store

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 6: Full verification + docs

**Files:**
- Modify: `CLAUDE.md` (Persistence / architecture note)

- [ ] **Step 1: Full multiplatform sweep**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: PASS on all targets — the new `recording`, `exercise/store`, `exercise/record` tests run on desktop/iOS-sim/Android; the ~340 pre-existing tests are green through the typealiases; iOS framework links (the iosMain `IosSampleFileIo` move compiles for Native). If any spirometry test needed editing, that is a regression — stop and investigate rather than editing the test.

- [ ] **Step 2: Emulator smoke of the persistence path** (mock sensor)

Complete one exercise; verify `files/exercises/exercise-<ms>/` holds `recording.csv` (non-empty) + `session.json` with the metrics, and that `recording.csv`'s header is `timestamp_ns,pressure_hpa`.

- [ ] **Step 3: Update CLAUDE.md**

In the Persistence section, add:

> Exercises now persist too: `ExerciseSessionStore` (`shared/.../exercise/store/`) writes each run's raw trace + engine metrics to `filesDir/exercises/exercise-<ms>/`, via an `ExerciseRecorder` (`SensorSource` decorator). The capture/store primitives are shared with spirometry under `shared/.../recording/` (`PressureSample`, `PressureRingBuffer`, `PressureSampleCsv`, `SampleFileIo`, `RecordingMeta`); the old `Spiro*` names are typealiases. iOS recorder wiring is a follow-up. Part of the unified-app roadmap (`docs/superpowers/specs/2026-09-29-unified-app-roadmap.md`).

- [ ] **Step 4: Commit**

```bash
git add CLAUDE.md
git commit -m "docs: exercises persist to a shared recording store (subsystem A)

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```
