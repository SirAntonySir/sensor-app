# Spirometry Mode — Phase 1: Data Foundation & Analysis Core — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Spirometry-grade raw capture (sensor-hub timestamps, max sampling rate, ring buffer), a persistent Attempt/Session store with metadata + CSV export, and a pure, versioned analysis library (FVC, FEV1, FEV1/FVC, PEF, FEF25-75, FET, BEV, plateau, quality checks, session evaluation) — surfaced through an Android "Spirometry lab" developer screen so real box experiments can start immediately.

**Architecture:** Three strictly separated layers per spec §7: *Capture* (ring buffer, no computation), *Session-Store* (persists raw samples + metadata after the manoeuvre), *Analysis* (pure functions running on stored data, never live, versioned so old sessions can be recomputed). All new code lives in `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/{capture,store,analysis}/` except the lab screen (androidApp) and platform file IO. The spirometry mode is deliberately **not** an `ExerciseType` — spec §1 requires full separation from the training program; only the sensor stack is shared.

**Tech Stack:** Kotlin Multiplatform (Kotlin 2.1.20), kotlinx-serialization-json, Compose (Android lab screen), JUnit/kotlin.test in commonTest + androidUnitTest.

**Spec:** `docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf` (German; section references like "§5" refer to it)

## Global Constraints

- Kotlin 2.1.20 / Compose MP 1.7.3 / JDK 21 / Android minSdk 26, compileSdk 36 (from `gradle/libs.versions.toml` + CLAUDE.md — do not bump).
- `kotlin.math` only in commonMain — JVM-only APIs (`Math.*`) do not compile on iOS.
- The `:shared` module has a build-time `jvm("desktop")` target (icon baker). **Avoid new `expect`/`actual` declarations** — every expect would need a desktop actual too. Use plain interfaces with platform implementations instead (pattern: `SensorLogger`).
- Capture layer: sensor-hub timestamps (`SensorEvent.timestamp` ns), never the system clock (spec §7). No computation on the capture path.
- Analysis runs only on stored data, never live (spec §7). Every stored attempt carries `analysisVersion`, `appVersion`, calibration info (spec §7 "Versionsstempel").
- Raw samples are ALWAYS persisted, including rejected attempts (spec §5: "Verworfene Versuche werden dennoch vollständig gespeichert").
- Health data is local-only by default (spec §9, DSGVO Art. 9). Do not wire Supabase for anything spirometry-related.
- German user-facing feedback strings must match spec §5 verbatim (they are copied into Task 9).
- Acceptance thresholds come from spec §5, not from ATS/ERS defaults you may know: BEV acceptable if `< 5 % FVC` **or** `< 0.10 L`; FET `≥ 6 s` or plateau; plateau `< 25 ml` volume gain in the last second; repeatability `≤ 150 ml` between the two best FVC values and the two best FEV1 values; ≥ 3 acceptable attempts; max 8 attempts; ≥ 30 s pause.
- Commit messages end with:
  `Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>`

## Out of scope — follow-up plans (do not build here)

- **Phase 2 — Guided measurement flow:** 8-phase signal-driven state machine (spec §3), exhale-to-start/abort gesture (§4), TTS + tones + haptics, FLAG_KEEP_SCREEN_ON + foreground service + immersive mode. Blocked on spec §10 open points (speaker-in-box interference test).
- **Phase 3 — Results & trends UI:** flow-volume loop with overlays, volume-time curve with FEV1 marker, session/trend/long-term views (§6), percent-of-baseline display + non-diagnostic disclaimer (§9).
- **Phase 4 — Calibration mode & context data:** calibration screen against reference volume (§8), person data (age/sex/height, §2), BTPS correction, iOS capture parity (CMAltimeter has no rate control; measure its real rate first).

---

### Task 1: Sensor-hub timestamps on PressureReading

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/sensor/SensorSource.kt`
- Modify: `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/sensor/AndroidBarometerSource.kt`
- Modify: `shared/src/iosMain/kotlin/com/bluewinglabs/sensorapp/sensor/IosBarometerSource.kt`
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/sensor/MockSensorSource.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/sensor/PressureReadingTimestampTest.kt`

**Interfaces:**
- Consumes: existing `PressureReading(pressure: Double, timestampMs: Long)`.
- Produces: `PressureReading(pressure: Double, timestampMs: Long, timestampNs: Long = timestampMs * 1_000_000)` — `timestampNs` is the monotonic sensor-hub timestamp; all existing call sites keep compiling via the default.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.sensor

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PressureReadingTimestampTest {
    @Test
    fun defaultsNanosFromMillis() {
        val r = PressureReading(pressure = 1000.0, timestampMs = 42L)
        assertEquals(42_000_000L, r.timestampNs)
    }

    @Test
    fun mockSourceEmitsMonotonicNanos() = runTest {
        val source = MockSensorSource()
        source.start()
        val a = source.pressureFlow.first()
        val b = source.pressureFlow.first()
        source.stop()
        assertTrue(b.timestampNs > a.timestampNs, "expected monotonic timestampNs, got ${a.timestampNs} -> ${b.timestampNs}")
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.sensor.PressureReadingTimestampTest`
Expected: FAIL — `timestampNs` unresolved.

- [ ] **Step 3: Implement**

In `SensorSource.kt`:

```kotlin
data class PressureReading(
    val pressure: Double,          // hPa
    val timestampMs: Long,         // wall clock, epoch ms (existing consumers)
    val timestampNs: Long = timestampMs * 1_000_000, // monotonic sensor-hub timestamp
)
```

In `AndroidBarometerSource.kt`, where the reading is built from the event (currently `PressureReading(event.values[0].toDouble(), currentTimeMillis())`):

```kotlin
PressureReading(
    pressure = event.values[0].toDouble(),
    timestampMs = currentTimeMillis(),
    timestampNs = event.timestamp, // sensor-hub clock, ns since boot
)
```

In `IosBarometerSource.kt` (the `CMAltitudeData` handler — `data.timestamp` is `CMLogItem.timestamp`, seconds since boot):

```kotlin
PressureReading(
    pressure = kpa * 10.0,
    timestampMs = currentTimeMillis(),
    timestampNs = (data.timestamp * 1_000_000_000).toLong(),
)
```

In `MockSensorSource.kt`, add a monotonic mark and pass it per emission:

```kotlin
private val timeMark = kotlin.time.TimeSource.Monotonic.markNow()
// in the emit loop:
PressureReading(
    pressure = value,
    timestampMs = currentTimeMillis(),
    timestampNs = timeMark.elapsedNow().inWholeNanoseconds,
)
```

- [ ] **Step 4: Run tests + build all targets**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: PASS (existing `BreathDetectorTest` etc. unaffected — the new field has a default).

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): carry sensor-hub nanosecond timestamps in PressureReading

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 2: Max-rate measurement source

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/sensor/SensorSourceProvider.kt`
- Modify: `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/sensor/AndroidBarometerSource.kt`
- Modify: `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/sensor/AndroidSensorSourceProvider.kt`

**Interfaces:**
- Produces: `SensorSourceProvider.createForMeasurement(forceMock: Boolean = false): SensorSource` — interface default delegates to `create(forceMock)`, so `IosSensorSourceProvider` and Swift call sites are untouched. Android override requests `SENSOR_DELAY_FASTEST`.

- [ ] **Step 1: Extend the interface (additive, Swift-safe)**

```kotlin
interface SensorSourceProvider {
    val barometerAvailable: Boolean
    fun create(forceMock: Boolean = false): SensorSource
    /** Max-rate source for spirometry capture. Defaults to the normal source. */
    fun createForMeasurement(forceMock: Boolean = false): SensorSource = create(forceMock)
}
```

- [ ] **Step 2: Parameterize the Android source's sampling rate**

`AndroidBarometerSource` gets a constructor parameter, defaulting to today's behavior (keep whatever constant the file currently passes to `registerListener` as the default value):

```kotlin
class AndroidBarometerSource(
    private val sensorManager: SensorManager,
    private val samplingPeriodUs: Int = SensorManager.SENSOR_DELAY_GAME,
) : SensorSource {
    // ... registerListener(listener, sensor, samplingPeriodUs)
}
```

`AndroidSensorSourceProvider` override:

```kotlin
override fun createForMeasurement(forceMock: Boolean): SensorSource =
    if (forceMock || !barometerAvailable) MockSensorSource()
    else AndroidBarometerSource(sensorManager, samplingPeriodUs = SensorManager.SENSOR_DELAY_FASTEST)
```

(Mirror the exact real-vs-mock branch the existing `create` uses.)

- [ ] **Step 3: Build all targets**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: PASS. (Real delivered rate is verified on-device via Task 7's `samplingStats` in the lab screen — spec §10 open point.)

- [ ] **Step 4: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): add max-rate createForMeasurement to SensorSourceProvider

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 3: Capture ring buffer

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/capture/SpiroCapture.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/capture/SpiroCaptureBufferTest.kt`

**Interfaces:**
- Produces: `data class SpiroSample(val timestampNs: Long, val pressureHpa: Double)` and `class SpiroCaptureBuffer(capacity: Int = 16_384)` with `add(SpiroSample)`, `snapshot(): List<SpiroSample>`, `clear()`, `val size: Int`. Used by every later task.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.capture

import kotlin.test.Test
import kotlin.test.assertEquals

class SpiroCaptureBufferTest {
    @Test
    fun keepsInsertionOrder() {
        val buf = SpiroCaptureBuffer(capacity = 4)
        (1..3).forEach { buf.add(SpiroSample(it.toLong(), 1000.0 + it)) }
        assertEquals(listOf(1L, 2L, 3L), buf.snapshot().map { it.timestampNs })
    }

    @Test
    fun dropsOldestWhenFull() {
        val buf = SpiroCaptureBuffer(capacity = 3)
        (1..5).forEach { buf.add(SpiroSample(it.toLong(), 1000.0)) }
        assertEquals(listOf(3L, 4L, 5L), buf.snapshot().map { it.timestampNs })
        assertEquals(3, buf.size)
    }

    @Test
    fun clearEmpties() {
        val buf = SpiroCaptureBuffer(capacity = 3)
        buf.add(SpiroSample(1L, 1000.0))
        buf.clear()
        assertEquals(0, buf.size)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBufferTest`
Expected: FAIL — classes don't exist.

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.capture

/** One raw barometer sample. Spec §7: sensor-hub timestamp, no computation at capture time. */
data class SpiroSample(val timestampNs: Long, val pressureHpa: Double)

/** In-memory ring buffer for the capture layer (spec §7). ~16k samples ≈ 5.5 min at 50 Hz. */
class SpiroCaptureBuffer(private val capacity: Int = DEFAULT_CAPACITY) {
    private val buffer = ArrayDeque<SpiroSample>(capacity)
    val size: Int get() = buffer.size

    fun add(sample: SpiroSample) {
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(sample)
    }

    fun snapshot(): List<SpiroSample> = buffer.toList()
    fun clear() = buffer.clear()

    companion object { const val DEFAULT_CAPACITY = 16_384 }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBufferTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): capture ring buffer with SpiroSample

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 4: Attempt CSV format (encode + decode)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpiroCsv.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpiroCsvTest.kt`

**Interfaces:**
- Consumes: `SpiroSample` (Task 3).
- Produces: `object SpiroCsv { const val HEADER = "timestamp_ns,pressure_hpa"; fun encode(samples: List<SpiroSample>): String; fun decode(text: String): List<SpiroSample> }`. Decode exists so stored sessions can be re-analyzed with newer logic (spec §7).

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals

class SpiroCsvTest {
    private val samples = listOf(
        SpiroSample(1_000_000L, 1013.25),
        SpiroSample(21_000_000L, 1013.5),
    )

    @Test
    fun encodesHeaderAndRows() {
        val text = SpiroCsv.encode(samples)
        assertEquals(
            "timestamp_ns,pressure_hpa\n1000000,1013.25\n21000000,1013.5\n",
            text,
        )
    }

    @Test
    fun roundTrips() {
        assertEquals(samples, SpiroCsv.decode(SpiroCsv.encode(samples)))
    }

    @Test
    fun decodeIgnoresBlankLines() {
        assertEquals(samples, SpiroCsv.decode(SpiroCsv.encode(samples) + "\n\n"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.SpiroCsvTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

object SpiroCsv {
    const val HEADER = "timestamp_ns,pressure_hpa"

    fun encode(samples: List<SpiroSample>): String = buildString {
        append(HEADER).append('\n')
        samples.forEach { append(it.timestampNs).append(',').append(it.pressureHpa).append('\n') }
    }

    fun decode(text: String): List<SpiroSample> =
        text.lineSequence()
            .drop(1)
            .filter { it.isNotBlank() }
            .map { line ->
                val comma = line.indexOf(',')
                SpiroSample(
                    timestampNs = line.substring(0, comma).trim().toLong(),
                    pressureHpa = line.substring(comma + 1).trim().toDouble(),
                )
            }
            .toList()
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.SpiroCsvTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): attempt CSV encode/decode

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 5: File IO abstraction + platform implementations

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpiroFileIo.kt`
- Create: `shared/src/androidMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/AndroidSpiroFileIo.kt`
- Create: `shared/src/iosMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/IosSpiroFileIo.kt`
- Test: `shared/src/androidUnitTest/kotlin/com/bluewinglabs/sensorapp/spirometry/store/AndroidSpiroFileIoTest.kt`

**Interfaces:**
- Produces: `interface SpiroFileIo` — plain interface (NOT expect/actual; the desktop target must not need an actual):

```kotlin
interface SpiroFileIo {
    fun writeText(relativePath: String, text: String)  // creates parent dirs
    fun readText(relativePath: String): String?        // null if missing
    fun list(relativeDir: String): List<String>        // entry names, [] if missing
    fun delete(relativePath: String)                   // recursive, no-op if missing
    fun absolutePath(relativePath: String): String
}
```

- [ ] **Step 1: Write the failing Android test** (JVM unit test with a temp dir — same approach as the existing `DebugSessionStoreTest` in `shared/src/androidUnitTest`)

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidSpiroFileIoTest {
    private fun newIo(): Pair<AndroidSpiroFileIo, File> {
        val dir = File.createTempFile("spiro", null).apply { delete(); mkdirs() }
        return AndroidSpiroFileIo(dir) to dir
    }

    @Test
    fun writeReadRoundTrip() {
        val (io, _) = newIo()
        io.writeText("s1/attempt-0.csv", "hello")
        assertEquals("hello", io.readText("s1/attempt-0.csv"))
    }

    @Test
    fun readMissingReturnsNull() {
        val (io, _) = newIo()
        assertNull(io.readText("nope.txt"))
    }

    @Test
    fun listAndRecursiveDelete() {
        val (io, _) = newIo()
        io.writeText("s1/a.csv", "a")
        io.writeText("s1/b.csv", "b")
        assertEquals(listOf("a.csv", "b.csv"), io.list("s1").sorted())
        io.delete("s1")
        assertEquals(emptyList(), io.list("s1"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.AndroidSpiroFileIoTest`
Expected: FAIL

- [ ] **Step 3: Implement common interface (code above) + Android impl**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import java.io.File

class AndroidSpiroFileIo(private val baseDir: File) : SpiroFileIo {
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

iOS impl (compile-only for now; exercised in Phase 4). Follow `IosSensorLogger`'s POSIX/`NSFileManager` style:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*

@OptIn(ExperimentalForeignApi::class)
class IosSpiroFileIo(private val baseDir: String) : SpiroFileIo {
    private val fm = NSFileManager.defaultManager

    private fun path(rel: String) = "$baseDir/$rel"

    override fun writeText(relativePath: String, text: String) {
        val p = path(relativePath)
        val dir = (p as NSString).stringByDeletingLastPathComponent
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        (text as NSString).writeToFile(p, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }

    override fun readText(relativePath: String): String? =
        NSString.stringWithContentsOfFile(path(relativePath), NSUTF8StringEncoding, null)

    override fun list(relativeDir: String): List<String> =
        (fm.contentsOfDirectoryAtPath(path(relativeDir), null) as? List<*>)
            ?.filterIsInstance<String>() ?: emptyList()

    override fun delete(relativePath: String) {
        fm.removeItemAtPath(path(relativePath), null)
    }

    override fun absolutePath(relativePath: String): String = path(relativePath)
}
```

- [ ] **Step 4: Run tests + link iOS framework**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.AndroidSpiroFileIoTest :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: PASS (fix iOS interop signatures if the linker complains — check `IosSensorLogger.kt` for the working idioms in this codebase).

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): SpiroFileIo abstraction with Android and iOS impls

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 6: Session store (Attempt/Session persistence + metadata)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStore.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStoreTest.kt` (with an in-memory `FakeSpiroFileIo` defined in the test file)

**Interfaces:**
- Consumes: `SpiroFileIo` (Task 5), `SpiroCsv`/`SpiroSample` (Tasks 3-4).
- Produces (used by Task 11 and by Phase 2/3 plans):

```kotlin
@Serializable
data class AttemptMeta(
    val index: Int,
    val startedAtEpochMs: Long,       // wall clock — spec §2 requires time of day
    val sensorSource: String,         // "barometer" | "mock"
    val deviceModel: String,
    val appVersion: String,
    val analysisVersion: Int,
    val calibrationId: String? = null,
    val calibrationLPerHpa: Double? = null,
    val baselinePressureHpa: Double? = null,  // doubles as ambient pressure (spec §2 Umgebung)
    val temperatureC: Double? = null,          // not measurable on-device yet; spec §10 open point
)

@Serializable
data class SessionMeta(
    val id: String,                    // "session-<epochMs>"
    val startedAtEpochMs: Long,
    val attemptCount: Int = 0,
    val bestAttemptIndex: Int? = null,
)

class SpirometrySessionStore(private val io: SpiroFileIo) {
    fun startSession(startedAtEpochMs: Long): SessionMeta
    fun appendAttempt(sessionId: String, samples: List<SpiroSample>, meta: AttemptMeta)
    fun session(sessionId: String): SessionMeta?
    fun updateSession(meta: SessionMeta)
    fun sessions(): List<SessionMeta>                          // newest first
    fun attemptMeta(sessionId: String, index: Int): AttemptMeta?
    fun attemptSamples(sessionId: String, index: Int): List<SpiroSample>
    fun attemptCsvPath(sessionId: String, index: Int): String  // for share/export
    fun delete(sessionId: String)
}
```

On-disk layout: `<base>/session-<ms>/session.json`, `attempt-<n>.csv`, `attempt-<n>.meta.json`.

- [ ] **Step 1: Check kotlinx-serialization-json is an explicit commonMain dependency**

Look in `gradle/libs.versions.toml` and `shared/build.gradle.kts`. The serialization *plugin* is applied (models use `@Serializable`), but `Json` needs the runtime. If `org.jetbrains.kotlinx:kotlinx-serialization-json` is not already a direct dependency, add it to the catalog (use the version bundled with Kotlin 2.1.x, `1.8.0`) and to `commonMain.dependencies`. Run `./gradlew :shared:allTests` to confirm the build still resolves.

- [ ] **Step 2: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class FakeSpiroFileIo : SpiroFileIo {
    val files = mutableMapOf<String, String>()
    override fun writeText(relativePath: String, text: String) { files[relativePath] = text }
    override fun readText(relativePath: String): String? = files[relativePath]
    override fun list(relativeDir: String): List<String> =
        files.keys.filter { it.startsWith("$relativeDir/") }
            .map { it.removePrefix("$relativeDir/").substringBefore('/') }
            .distinct()
    override fun delete(relativePath: String) {
        files.keys.filter { it == relativePath || it.startsWith("$relativePath/") }
            .forEach { files.remove(it) }
    }
    override fun absolutePath(relativePath: String): String = "/fake/$relativePath"
}

class SpirometrySessionStoreTest {
    private val samples = listOf(SpiroSample(1L, 1000.0), SpiroSample(2L, 1000.5))
    private fun meta(index: Int) = AttemptMeta(
        index = index, startedAtEpochMs = 100L + index, sensorSource = "mock",
        deviceModel = "test", appVersion = "dev", analysisVersion = 1,
    )

    @Test
    fun sessionRoundTrip() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        val s = store.startSession(1000L)
        assertEquals("session-1000", s.id)
        store.appendAttempt(s.id, samples, meta(0))
        store.appendAttempt(s.id, samples, meta(1))
        assertEquals(2, store.session(s.id)?.attemptCount)
        assertEquals(samples, store.attemptSamples(s.id, 1))
        assertEquals("mock", store.attemptMeta(s.id, 0)?.sensorSource)
    }

    @Test
    fun sessionsNewestFirst() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        store.startSession(1000L)
        store.startSession(2000L)
        assertEquals(listOf("session-2000", "session-1000"), store.sessions().map { it.id })
    }

    @Test
    fun deleteRemovesSession() {
        val store = SpirometrySessionStore(FakeSpiroFileIo())
        val s = store.startSession(1000L)
        store.appendAttempt(s.id, samples, meta(0))
        store.delete(s.id)
        assertNull(store.session(s.id))
        assertEquals(emptyList(), store.sessions())
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStoreTest`
Expected: FAIL

- [ ] **Step 4: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// (AttemptMeta / SessionMeta data classes exactly as in the Interfaces block above)

class SpirometrySessionStore(private val io: SpiroFileIo) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun startSession(startedAtEpochMs: Long): SessionMeta {
        val meta = SessionMeta(id = "session-$startedAtEpochMs", startedAtEpochMs = startedAtEpochMs)
        io.writeText("${meta.id}/session.json", json.encodeToString(SessionMeta.serializer(), meta))
        return meta
    }

    fun appendAttempt(sessionId: String, samples: List<SpiroSample>, meta: AttemptMeta) {
        io.writeText("$sessionId/attempt-${meta.index}.csv", SpiroCsv.encode(samples))
        io.writeText("$sessionId/attempt-${meta.index}.meta.json", json.encodeToString(AttemptMeta.serializer(), meta))
        session(sessionId)?.let { s ->
            updateSession(s.copy(attemptCount = maxOf(s.attemptCount, meta.index + 1)))
        }
    }

    fun session(sessionId: String): SessionMeta? =
        io.readText("$sessionId/session.json")?.let { json.decodeFromString(SessionMeta.serializer(), it) }

    fun updateSession(meta: SessionMeta) {
        io.writeText("${meta.id}/session.json", json.encodeToString(SessionMeta.serializer(), meta))
    }

    fun sessions(): List<SessionMeta> =
        io.list("").filter { it.startsWith("session-") }
            .mapNotNull { session(it) }
            .sortedByDescending { it.startedAtEpochMs }

    fun attemptMeta(sessionId: String, index: Int): AttemptMeta? =
        io.readText("$sessionId/attempt-$index.meta.json")
            ?.let { json.decodeFromString(AttemptMeta.serializer(), it) }

    fun attemptSamples(sessionId: String, index: Int): List<SpiroSample> =
        io.readText("$sessionId/attempt-$index.csv")?.let(SpiroCsv::decode) ?: emptyList()

    fun attemptCsvPath(sessionId: String, index: Int): String =
        io.absolutePath("$sessionId/attempt-$index.csv")

    fun delete(sessionId: String) = io.delete(sessionId)
}
```

Note: `io.list("")` must list the base dir — verify `AndroidSpiroFileIo.list("")` handles the empty relative path (`File(baseDir, "")` is fine on JVM; add a test to `AndroidSpiroFileIoTest` if in doubt).

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.store.*"`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add shared/src gradle/libs.versions.toml shared/build.gradle.kts
git commit -m "feat(spiro): session store persisting raw attempts with versioned metadata

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 7: Signal processing (pressure→volume→flow, sampling stats)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SignalProcessing.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SignalProcessingTest.kt`

**Interfaces:**
- Consumes: `SpiroSample`.
- Produces:

```kotlin
const val SPIRO_ANALYSIS_VERSION = 1
/** Uncalibrated placeholder: L of exhaled volume per hPa of box overpressure (≈10 L box). Spec §8: real value comes from the calibration mode (Phase 4). */
const val DEFAULT_K_L_PER_HPA = 0.01

class FlowVolumeSeries(
    val timeS: DoubleArray,    // seconds, rebased to first sample
    val volumeL: DoubleArray,  // cumulative exhaled volume (k · Δpressure)
    val flowLs: DoubleArray,   // smoothed flow, L/s
)

object SignalProcessing {
    fun baseline(samples: List<SpiroSample>, windowCount: Int = 50): Double
    fun toSeries(samples: List<SpiroSample>, baselineHpa: Double,
                 kLPerHpa: Double = DEFAULT_K_L_PER_HPA, smoothWindow: Int = 5): FlowVolumeSeries
    fun movingAverage(values: DoubleArray, window: Int): DoubleArray
}

data class SamplingStats(val count: Int, val meanHz: Double, val minIntervalMs: Double,
                         val maxIntervalMs: Double, val batchedShare: Double)
fun samplingStats(samples: List<SpiroSample>): SamplingStats
```

Physics note for the implementer: the phone sits in a closed box; exhaling into the box raises pressure ~linearly with added volume (isothermal ideal gas: ΔV ≈ V_box·ΔP/P₀), so cumulative volume = k·Δp and flow = dV/dt. `k` is device/box-specific — all absolute values scale with it, but FEV1/FVC (Tiffeneau) is calibration-independent. `batchedShare` = fraction of inter-sample intervals < 2 ms, which reveals batched delivery with interpolated timestamps (spec §10 open point 1).

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignalProcessingTest {
    @Test
    fun baselineAveragesLeadIn() {
        val samples = (0 until 100).map { SpiroSample(it * 20_000_000L, if (it < 50) 1000.0 else 1010.0) }
        assertEquals(1000.0, SignalProcessing.baseline(samples, windowCount = 50), 1e-9)
    }

    @Test
    fun constantSlopeGivesConstantFlow() {
        // pressure rises 0.5 hPa per 20 ms => with k=0.01 L/hPa: 0.25 L/s
        val samples = (0 until 200).map { SpiroSample(it * 20_000_000L, 1000.0 + it * 0.5) }
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        val mid = s.flowLs.slice(20..180)
        assertTrue(mid.all { abs(it - 0.25) < 0.01 }, "expected ~0.25 L/s, got ${mid.take(5)}")
        assertEquals(0.0, s.volumeL[0], 1e-6)
        assertEquals(199 * 0.5 * 0.01, s.volumeL.last(), 0.01)
    }

    @Test
    fun samplingStatsDetectsRateAndGaps() {
        val samples = (0 until 100).map { SpiroSample(it * 25_000_000L, 1000.0) } // 40 Hz
        val stats = samplingStats(samples)
        assertEquals(40.0, stats.meanHz, 0.5)
        assertEquals(25.0, stats.minIntervalMs, 0.1)
        assertEquals(0.0, stats.batchedShare, 1e-9)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessingTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

const val SPIRO_ANALYSIS_VERSION = 1
const val DEFAULT_K_L_PER_HPA = 0.01

class FlowVolumeSeries(val timeS: DoubleArray, val volumeL: DoubleArray, val flowLs: DoubleArray)

object SignalProcessing {
    fun baseline(samples: List<SpiroSample>, windowCount: Int = 50): Double =
        samples.take(windowCount).map { it.pressureHpa }.average()

    fun movingAverage(values: DoubleArray, window: Int): DoubleArray {
        if (window <= 1) return values.copyOf()
        val half = window / 2
        return DoubleArray(values.size) { i ->
            var sum = 0.0
            var n = 0
            for (j in (i - half)..(i + half)) {
                if (j in values.indices) { sum += values[j]; n++ }
            }
            sum / n
        }
    }

    fun toSeries(
        samples: List<SpiroSample>,
        baselineHpa: Double,
        kLPerHpa: Double = DEFAULT_K_L_PER_HPA,
        smoothWindow: Int = 5,
    ): FlowVolumeSeries {
        require(samples.size >= 2) { "need at least 2 samples" }
        val t0 = samples.first().timestampNs
        val t = DoubleArray(samples.size) { (samples[it].timestampNs - t0) / 1e9 }
        val raw = DoubleArray(samples.size) { (samples[it].pressureHpa - baselineHpa) * kLPerHpa }
        val v = movingAverage(raw, smoothWindow)
        val flow = DoubleArray(samples.size) { i ->
            when (i) {
                0 -> 0.0
                samples.lastIndex -> (v[i] - v[i - 1]) / (t[i] - t[i - 1])
                else -> (v[i + 1] - v[i - 1]) / (t[i + 1] - t[i - 1])
            }
        }
        return FlowVolumeSeries(t, v, movingAverage(flow, smoothWindow))
    }
}

data class SamplingStats(
    val count: Int,
    val meanHz: Double,
    val minIntervalMs: Double,
    val maxIntervalMs: Double,
    val batchedShare: Double,
)

fun samplingStats(samples: List<SpiroSample>): SamplingStats {
    if (samples.size < 2) return SamplingStats(samples.size, 0.0, 0.0, 0.0, 0.0)
    val intervalsMs = (1 until samples.size).map {
        (samples[it].timestampNs - samples[it - 1].timestampNs) / 1e6
    }
    val spanS = (samples.last().timestampNs - samples.first().timestampNs) / 1e9
    return SamplingStats(
        count = samples.size,
        meanHz = (samples.size - 1) / spanS,
        minIntervalMs = intervalsMs.min(),
        maxIntervalMs = intervalsMs.max(),
        batchedShare = intervalsMs.count { it < 2.0 }.toDouble() / intervalsMs.size,
    )
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessingTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): pressure-to-flow signal processing and sampling diagnostics

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 8: Manoeuvre analyzer (FVC, FEV1, PEF, FEF25-75, FET, BEV, plateau)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/ManoeuvreAnalyzer.kt`
- Create (test util): `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SyntheticManoeuvre.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/ManoeuvreAnalyzerTest.kt`

**Interfaces:**
- Consumes: `FlowVolumeSeries` (Task 7).
- Produces:

```kotlin
data class SpiroMetrics(
    val fvcL: Double,
    val fev1L: Double,
    val ratioPercent: Double,   // FEV1/FVC · 100 (Tiffeneau) — calibration-independent
    val pefLs: Double,          // systematically underestimated at 40 Hz — UI must label "orientierend" (spec §1)
    val fef2575Ls: Double?,
    val fetS: Double,
    val bevL: Double,
    val timeZeroS: Double,      // back-extrapolated start, in series time
    val endIdx: Int,            // index of end of forced exhale
    val plateauReached: Boolean,
)

object ManoeuvreAnalyzer {
    const val END_FLOW_LS = 0.025      // exhale considered ended below this flow
    const val PLATEAU_VOLUME_L = 0.025 // spec §5: < 25 ml gain in the last second
    fun analyze(series: FlowVolumeSeries): SpiroMetrics?   // null if no usable exhale found
    fun volumeAt(series: FlowVolumeSeries, t: Double): Double  // linear interpolation
}
```

Algorithm (standard back-extrapolation): find the flow maximum (PEF). Draw the tangent through the volume-time curve at that point with slope = PEF; its intersection with V=0 is `timeZero`. `bevL` = actual interpolated volume at `timeZero` (volume "smuggled out" before the official start — spec §2). `fev1L` = volume at `timeZero + 1 s`. `endIdx` = first index after PEF where flow stays < `END_FLOW_LS` for ≥ 0.2 s (else last index). `fvcL` = max volume up to `endIdx`. `fetS = t[endIdx] − timeZero`. Plateau: volume gain over the last 1 s before `endIdx` < 25 ml. FEF25-75 = `0.5·FVC / (t(75 % FVC) − t(25 % FVC))` (null if times not found).

- [ ] **Step 1: Write the synthetic manoeuvre generator (test util)**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.exp

/** Ideal FVC blow: linear flow rise to PEF over riseS, then exponential decay. */
object SyntheticManoeuvre {
    fun volumeAt(te: Double, fvcL: Double, pefLs: Double, riseS: Double): Double {
        val riseVol = 0.5 * pefLs * riseS
        val tau = (fvcL - riseVol) / pefLs
        return when {
            te <= 0 -> 0.0
            te < riseS -> 0.5 * pefLs * te * te / riseS
            else -> riseVol + pefLs * tau * (1 - exp(-(te - riseS) / tau))
        }
    }

    fun pressureTrace(
        fvcL: Double = 4.0,
        pefLs: Double = 8.0,
        riseS: Double = 0.08,
        dtS: Double = 0.025,           // 40 Hz, like the real setup
        kLPerHpa: Double = 0.01,
        baselineHpa: Double = 1000.0,
        leadInS: Double = 1.0,
        totalS: Double = 9.0,
        mutate: (te: Double, volumeL: Double) -> Double = { _, v -> v },
    ): List<SpiroSample> {
        val samples = mutableListOf<SpiroSample>()
        var t = 0.0
        while (t < totalS) {
            val te = t - leadInS
            val v = mutate(te, volumeAt(te, fvcL, pefLs, riseS))
            samples += SpiroSample((t * 1e9).toLong(), baselineHpa + v / kLPerHpa)
            t += dtS
        }
        return samples
    }
}
```

- [ ] **Step 2: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ManoeuvreAnalyzerTest {
    private fun series(samples: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>) =
        SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)

    @Test
    fun recoversMetricsOfIdealBlow() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace())))
        val expectedFev1 = SyntheticManoeuvre.volumeAt(1.0, 4.0, 8.0, 0.08)
        assertEquals(4.0, m.fvcL, 0.05)                       // FVC within ~1 %
        assertEquals(expectedFev1, m.fev1L, 0.12)             // FEV1 within ~3 %
        assertEquals(m.fev1L / m.fvcL * 100, m.ratioPercent, 0.01)
        assertTrue(m.pefLs > 8.0 * 0.75, "PEF too low: ${m.pefLs}") // smoothing shaves the peak
        assertTrue(m.pefLs <= 8.0 * 1.05)
        assertTrue(m.bevL < 0.10, "clean start should have tiny BEV, got ${m.bevL}")
        assertTrue(m.plateauReached)
        assertNotNull(m.fef2575Ls)
    }

    @Test
    fun timeZeroNearRealStart() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace(leadInS = 1.0))))
        assertEquals(1.0, m.timeZeroS, 0.15)
    }

    @Test
    fun truncatedBlowHasNoPlateau() {
        val m = assertNotNull(
            ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace(totalS = 1.0 + 1.2)))
        )
        assertTrue(!m.plateauReached)
        assertTrue(m.fetS < 6.0)
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzerTest`
Expected: FAIL

- [ ] **Step 4: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

data class SpiroMetrics(
    val fvcL: Double,
    val fev1L: Double,
    val ratioPercent: Double,
    val pefLs: Double,
    val fef2575Ls: Double?,
    val fetS: Double,
    val bevL: Double,
    val timeZeroS: Double,
    val endIdx: Int,
    val plateauReached: Boolean,
)

object ManoeuvreAnalyzer {
    const val END_FLOW_LS = 0.025
    const val PLATEAU_VOLUME_L = 0.025
    private const val END_SUSTAIN_S = 0.2
    private const val MIN_PEF_LS = 0.5   // below this there was no forced exhale

    fun volumeAt(series: FlowVolumeSeries, t: Double): Double {
        val ts = series.timeS
        if (t <= ts.first()) return series.volumeL.first()
        if (t >= ts.last()) return series.volumeL.last()
        var i = 1
        while (ts[i] < t) i++
        val f = (t - ts[i - 1]) / (ts[i] - ts[i - 1])
        return series.volumeL[i - 1] + f * (series.volumeL[i] - series.volumeL[i - 1])
    }

    fun analyze(series: FlowVolumeSeries): SpiroMetrics? {
        val n = series.timeS.size
        if (n < 10) return null
        var pefIdx = 0
        for (i in 0 until n) if (series.flowLs[i] > series.flowLs[pefIdx]) pefIdx = i
        val pef = series.flowLs[pefIdx]
        if (pef < MIN_PEF_LS) return null

        // Back-extrapolation: tangent with slope PEF through (t_pef, v_pef), crossing V=0.
        val timeZero = series.timeS[pefIdx] - series.volumeL[pefIdx] / pef
        val bev = volumeAt(series, timeZero).coerceAtLeast(0.0)

        // End of forced exhale: flow below threshold sustained END_SUSTAIN_S.
        var endIdx = n - 1
        var belowSince = -1.0
        for (i in pefIdx until n) {
            if (series.flowLs[i] < END_FLOW_LS) {
                if (belowSince < 0) belowSince = series.timeS[i]
                if (series.timeS[i] - belowSince >= END_SUSTAIN_S) { endIdx = i; break }
            } else belowSince = -1.0
        }

        var fvc = 0.0
        for (i in 0..endIdx) if (series.volumeL[i] > fvc) fvc = series.volumeL[i]
        if (fvc <= 0.0) return null

        val fev1 = volumeAt(series, timeZero + 1.0)
        val fet = series.timeS[endIdx] - timeZero
        val plateau = fvc - volumeAt(series, series.timeS[endIdx] - 1.0) < PLATEAU_VOLUME_L

        val t25 = timeOfVolume(series, 0.25 * fvc, endIdx)
        val t75 = timeOfVolume(series, 0.75 * fvc, endIdx)
        val fef2575 = if (t25 != null && t75 != null && t75 > t25) 0.5 * fvc / (t75 - t25) else null

        return SpiroMetrics(
            fvcL = fvc,
            fev1L = fev1,
            ratioPercent = fev1 / fvc * 100.0,
            pefLs = pef,
            fef2575Ls = fef2575,
            fetS = fet,
            bevL = bev,
            timeZeroS = timeZero,
            endIdx = endIdx,
            plateauReached = plateau,
        )
    }

    private fun timeOfVolume(series: FlowVolumeSeries, target: Double, endIdx: Int): Double? {
        for (i in 1..endIdx) {
            if (series.volumeL[i] >= target) {
                val dv = series.volumeL[i] - series.volumeL[i - 1]
                if (dv == 0.0) return series.timeS[i]
                val f = (target - series.volumeL[i - 1]) / dv
                return series.timeS[i - 1] + f * (series.timeS[i] - series.timeS[i - 1])
            }
        }
        return null
    }
}
```

(If a tolerance in Step 2 proves slightly off against this implementation, adjust the *tolerance*, not the algorithm — but investigate anything off by more than ~10 %.)

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzerTest`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): manoeuvre analyzer computing FVC/FEV1/PEF/FEF25-75/FET/BEV

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 9: Quality checks + user feedback strings

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/QualityChecker.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/QualityCheckerTest.kt`

**Interfaces:**
- Consumes: `FlowVolumeSeries`, `SpiroMetrics`, `SyntheticManoeuvre` (tests).
- Produces:

```kotlin
enum class QualityIssue { HesitantStart, Cough, TooShort, Leak, LowEffort }

data class AttemptQuality(val acceptable: Boolean, val issues: List<QualityIssue>)

object QualityChecker {
    fun check(series: FlowVolumeSeries, metrics: SpiroMetrics, sessionBestPefLs: Double? = null): AttemptQuality
}

/** Spec §5 feedback table — verbatim, never phrased as an error message. */
fun feedbackDe(issue: QualityIssue): String
```

Acceptance per spec §5: `HesitantStart` if NOT (`bev < 5 % FVC` OR `bev < 0.10 L`). `TooShort` if `fet < 6 s` AND no plateau. `Cough` if within the first second after timeZero the flow drops below 50 % of the running peak and rebounds above 80 % of it within 0.3 s. `Leak` if volume falls > 50 ml below its running max sustained > 0.3 s during the exhale ("kein Druckeinbruch im Verlauf"). `LowEffort` (advisory only, does not reject) if `pef < 60 %` of the session's best PEF. Cough/leak numeric thresholds are our engineering choices (spec gives none) — keep them as named constants for tuning.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class QualityCheckerTest {
    private fun analyzed(samples: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>):
        Pair<FlowVolumeSeries, SpiroMetrics> {
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        return s to assertNotNull(ManoeuvreAnalyzer.analyze(s))
    }

    @Test
    fun cleanBlowIsAcceptable() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace())
        val q = QualityChecker.check(s, m)
        assertTrue(q.acceptable, "unexpected issues: ${q.issues}")
    }

    @Test
    fun slowLeakInStartIsHesitant() {
        // 0.35 L/s dribble for 1 s before the real blow => BEV ≈ 0.35 L (> 0.10 L and > 5 % of 4 L)
        val samples = SyntheticManoeuvre.pressureTrace(leadInS = 2.0) { te, v ->
            if (te < 0) 0.0 else v
        }.let { trace ->
            trace.map { sample ->
                val t = sample.timestampNs / 1e9
                val dribble = when {
                    t < 1.0 -> 0.0
                    t < 2.0 -> 0.35 * (t - 1.0)
                    else -> 0.35
                }
                sample.copy(pressureHpa = sample.pressureHpa + dribble / 0.01)
            }
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.HesitantStart in QualityChecker.check(s, m).issues)
    }

    @Test
    fun truncatedBlowIsTooShort() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace(totalS = 2.2))
        assertTrue(QualityIssue.TooShort in QualityChecker.check(s, m).issues)
    }

    @Test
    fun coughNotchDetected() {
        // Freeze volume for 150 ms at te=0.4 (flow collapses), then snap back (flow spike).
        val samples = SyntheticManoeuvre.pressureTrace { te, v ->
            if (te in 0.4..0.55) SyntheticManoeuvre.volumeAt(0.4, 4.0, 8.0, 0.08) else v
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.Cough in QualityChecker.check(s, m).issues)
    }

    @Test
    fun pressureCollapseIsLeak() {
        // After te=1.5 s the volume signal decays 0.3 L/s for 0.5 s — box is leaking.
        val samples = SyntheticManoeuvre.pressureTrace { te, v ->
            when {
                te < 1.5 -> v
                te < 2.0 -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.3 * (te - 1.5)
                else -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.15
            }
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.Leak in QualityChecker.check(s, m).issues)
    }

    @Test
    fun weakBlowVsSessionBestIsLowEffortButStillAcceptable() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace(pefLs = 4.0, fvcL = 3.8))
        val q = QualityChecker.check(s, m, sessionBestPefLs = 8.0)
        assertTrue(QualityIssue.LowEffort in q.issues)
        assertTrue(q.acceptable)
    }

    @Test
    fun feedbackStringsMatchSpec() {
        kotlin.test.assertEquals(
            "Beginnen Sie kräftiger — sofort nach dem Einatmen ausstoßen.",
            feedbackDe(QualityIssue.HesitantStart),
        )
        kotlin.test.assertEquals(
            "Pusten Sie länger weiter, auch wenn kaum noch Luft kommt.",
            feedbackDe(QualityIssue.TooShort),
        )
        kotlin.test.assertEquals(
            "Der Versuch war durch Husten gestört. Bitte wiederholen.",
            feedbackDe(QualityIssue.Cough),
        )
        kotlin.test.assertEquals(
            "Umschließen Sie das Mundstück fester mit den Lippen.",
            feedbackDe(QualityIssue.Leak),
        )
        kotlin.test.assertEquals(
            "Atmen Sie beim nächsten Mal noch kräftiger aus.",
            feedbackDe(QualityIssue.LowEffort),
        )
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.QualityCheckerTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

enum class QualityIssue { HesitantStart, Cough, TooShort, Leak, LowEffort }

data class AttemptQuality(val acceptable: Boolean, val issues: List<QualityIssue>)

object QualityChecker {
    // Spec §5 limits
    private const val BEV_ABS_L = 0.10
    private const val BEV_FVC_FRACTION = 0.05
    private const val MIN_FET_S = 6.0
    // Engineering choices (spec gives no numbers) — tune against real recordings
    private const val COUGH_DROP_FRACTION = 0.5
    private const val COUGH_REBOUND_FRACTION = 0.8
    private const val COUGH_WINDOW_S = 0.3
    private const val COUGH_MIN_PEAK_LS = 1.0
    private const val LEAK_DROP_L = 0.05
    private const val LEAK_SUSTAIN_S = 0.3
    private const val LOW_EFFORT_PEF_FRACTION = 0.6

    private val DISQUALIFYING = setOf(
        QualityIssue.HesitantStart, QualityIssue.Cough, QualityIssue.TooShort, QualityIssue.Leak,
    )

    fun check(
        series: FlowVolumeSeries,
        metrics: SpiroMetrics,
        sessionBestPefLs: Double? = null,
    ): AttemptQuality {
        val issues = mutableListOf<QualityIssue>()
        val bevOk = metrics.bevL < BEV_FVC_FRACTION * metrics.fvcL || metrics.bevL < BEV_ABS_L
        if (!bevOk) issues += QualityIssue.HesitantStart
        if (metrics.fetS < MIN_FET_S && !metrics.plateauReached) issues += QualityIssue.TooShort
        if (coughInFirstSecond(series, metrics.timeZeroS)) issues += QualityIssue.Cough
        if (leakDetected(series, metrics)) issues += QualityIssue.Leak
        if (sessionBestPefLs != null && metrics.pefLs < LOW_EFFORT_PEF_FRACTION * sessionBestPefLs) {
            issues += QualityIssue.LowEffort
        }
        return AttemptQuality(acceptable = issues.none { it in DISQUALIFYING }, issues = issues)
    }

    internal fun coughInFirstSecond(series: FlowVolumeSeries, timeZeroS: Double): Boolean {
        var peak = 0.0
        var dropAt = -1.0
        for (i in series.timeS.indices) {
            val t = series.timeS[i]
            if (t < timeZeroS) continue
            if (t > timeZeroS + 1.0) break
            val f = series.flowLs[i]
            if (f > peak) { peak = f; dropAt = -1.0; continue }
            if (peak > COUGH_MIN_PEAK_LS && f < COUGH_DROP_FRACTION * peak && dropAt < 0) dropAt = t
            if (dropAt >= 0 && f > COUGH_REBOUND_FRACTION * peak && t - dropAt <= COUGH_WINDOW_S) return true
        }
        return false
    }

    internal fun leakDetected(series: FlowVolumeSeries, metrics: SpiroMetrics): Boolean {
        var runningMax = 0.0
        var belowSince = -1.0
        for (i in series.timeS.indices) {
            val t = series.timeS[i]
            if (t < metrics.timeZeroS) continue
            if (i > metrics.endIdx) break
            val v = series.volumeL[i]
            if (v >= runningMax - LEAK_DROP_L) {
                if (v > runningMax) runningMax = v
                belowSince = -1.0
            } else if (belowSince < 0) {
                belowSince = t
            } else if (t - belowSince > LEAK_SUSTAIN_S) {
                return true
            }
        }
        return false
    }
}

/** Spec §5: concrete, actionable, never an error message. */
fun feedbackDe(issue: QualityIssue): String = when (issue) {
    QualityIssue.HesitantStart -> "Beginnen Sie kräftiger — sofort nach dem Einatmen ausstoßen."
    QualityIssue.TooShort -> "Pusten Sie länger weiter, auch wenn kaum noch Luft kommt."
    QualityIssue.Cough -> "Der Versuch war durch Husten gestört. Bitte wiederholen."
    QualityIssue.Leak -> "Umschließen Sie das Mundstück fester mit den Lippen."
    QualityIssue.LowEffort -> "Atmen Sie beim nächsten Mal noch kräftiger aus."
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.QualityCheckerTest`
Expected: PASS (the cough/leak synthetic tests exercise heuristics — if one misses, tune the named constants, re-run, and note the change in the commit message).

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): attempt quality checks with spec feedback strings

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 10: Session evaluator (reproducibility, best attempt)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SessionEvaluator.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SessionEvaluatorTest.kt`

**Interfaces:**
- Consumes: `SpiroMetrics`, `AttemptQuality`.
- Produces:

```kotlin
data class SessionEvaluation(
    val acceptableCount: Int,
    val bestAttemptIndex: Int?,   // highest FVC+FEV1 among acceptable attempts
    val reproducible: Boolean,    // two best FVC within 150 ml AND two best FEV1 within 150 ml
    val complete: Boolean,        // ≥ 3 acceptable AND reproducible
    val attemptLimitReached: Boolean, // ≥ 8 attempts (spec §5: abort with notice)
)

object SessionEvaluator {
    const val MIN_ACCEPTABLE = 3
    const val MAX_ATTEMPTS = 8
    const val REPRO_TOLERANCE_L = 0.150
    const val MIN_PAUSE_S = 30      // enforced by the guided flow in Phase 2
    fun evaluate(attempts: List<Pair<SpiroMetrics, AttemptQuality>>): SessionEvaluation
}
```

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionEvaluatorTest {
    private fun metrics(fvc: Double, fev1: Double) = SpiroMetrics(
        fvcL = fvc, fev1L = fev1, ratioPercent = fev1 / fvc * 100, pefLs = 8.0,
        fef2575Ls = null, fetS = 7.0, bevL = 0.05, timeZeroS = 1.0, endIdx = 100, plateauReached = true,
    )
    private val ok = AttemptQuality(acceptable = true, issues = emptyList())
    private val bad = AttemptQuality(acceptable = false, issues = listOf(QualityIssue.Cough))

    @Test
    fun completeSession() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.00, 3.20) to ok,
            metrics(4.10, 3.30) to ok,
            metrics(4.05, 3.25) to ok,
        ))
        assertEquals(3, e.acceptableCount)
        assertEquals(1, e.bestAttemptIndex)   // 4.10 + 3.30 is largest
        assertTrue(e.reproducible)            // 4.10 vs 4.05 = 50 ml; 3.30 vs 3.25 = 50 ml
        assertTrue(e.complete)
    }

    @Test
    fun scatteredFvcIsNotReproducible() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.40, 3.30) to ok,
            metrics(4.00, 3.28) to ok,
            metrics(3.60, 3.26) to ok,
        ))
        assertFalse(e.reproducible)   // 4.40 vs 4.00 = 400 ml > 150 ml
        assertFalse(e.complete)
    }

    @Test
    fun rejectedAttemptsDoNotCount() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.0, 3.2) to ok,
            metrics(4.0, 3.2) to bad,
            metrics(4.0, 3.2) to ok,
        ))
        assertEquals(2, e.acceptableCount)
        assertFalse(e.complete)
    }

    @Test
    fun attemptLimit() {
        val attempts = List(8) { metrics(4.0, 3.2) to bad }
        assertTrue(SessionEvaluator.evaluate(attempts).attemptLimitReached)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluatorTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.analysis

data class SessionEvaluation(
    val acceptableCount: Int,
    val bestAttemptIndex: Int?,
    val reproducible: Boolean,
    val complete: Boolean,
    val attemptLimitReached: Boolean,
)

object SessionEvaluator {
    const val MIN_ACCEPTABLE = 3
    const val MAX_ATTEMPTS = 8
    const val REPRO_TOLERANCE_L = 0.150
    const val MIN_PAUSE_S = 30

    fun evaluate(attempts: List<Pair<SpiroMetrics, AttemptQuality>>): SessionEvaluation {
        val acceptable = attempts.withIndex().filter { it.value.second.acceptable }
        val best = acceptable.maxByOrNull { it.value.first.fvcL + it.value.first.fev1L }?.index
        val fvcs = acceptable.map { it.value.first.fvcL }.sortedDescending()
        val fev1s = acceptable.map { it.value.first.fev1L }.sortedDescending()
        val reproducible = fvcs.size >= 2 &&
            fvcs[0] - fvcs[1] <= REPRO_TOLERANCE_L &&
            fev1s[0] - fev1s[1] <= REPRO_TOLERANCE_L
        return SessionEvaluation(
            acceptableCount = acceptable.size,
            bestAttemptIndex = best,
            reproducible = reproducible,
            complete = acceptable.size >= MIN_ACCEPTABLE && reproducible,
            attemptLimitReached = attempts.size >= MAX_ATTEMPTS,
        )
    }
}
```

- [ ] **Step 4: Run all spirometry tests**

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.*"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): session evaluator with spec reproducibility rules

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 11: Android "Spirometry lab" screen + wiring

**Files:**
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/SpirometryLabScreen.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/di/SensorModule.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/navigation/NavGraph.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/settings/SettingsScreen.kt`
- Modify (if needed): `androidApp/src/androidMain/res/xml/file_paths.xml`
- Modify: `CLAUDE.md` (document the new subsystem)

**Interfaces:**
- Consumes: `SensorSourceProvider.createForMeasurement` (Task 2), `SpiroCaptureBuffer`/`SpiroSample` (Task 3), `SpirometrySessionStore`/`AttemptMeta` (Task 6), `SignalProcessing`/`samplingStats` (Task 7), `ManoeuvreAnalyzer` (Task 8), `QualityChecker`/`feedbackDe` (Task 9).
- Produces: developer-facing screen (route `"spiroLab"`, linked from the Settings → Developer section) to record attempts in the box, persist them, and see metrics + sampling diagnostics. This is a lab tool, NOT the final guided mode (that is Phase 2).

- [ ] **Step 1: DI — register the store**

In `SensorModule.kt` add (imports: `com.bluewinglabs.sensorapp.spirometry.store.*`, `java.io.File`):

```kotlin
single { SpirometrySessionStore(AndroidSpiroFileIo(File(androidContext().filesDir, "spirometry"))) }
```

- [ ] **Step 2: Build the screen**

`SpirometryLabScreen.kt` — mirror the structure/idioms of `SensorDebugScreen.kt` (koinInject, lifecycle-aware collection, FileProvider share):

```kotlin
package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

        val sid = sessionId ?: store.startSession(System.currentTimeMillis()).id.also {
            sessionId = it
            attemptIndex = 0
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

        val series = SignalProcessing.toSeries(samples, baseline)
        lastMetrics = ManoeuvreAnalyzer.analyze(series)
        lastQuality = lastMetrics?.let { QualityChecker.check(series, it) }
        lastStats = samplingStats(samples)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spirometry lab") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).padding(16.dp).fillMaxSize(),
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
                            Text("n=${s.count}  mean=${fmt(s.meanHz)} Hz  min=${fmt(s.minIntervalMs)} ms  max=${fmt(s.maxIntervalMs)} ms")
                            Text("batched share: ${fmt(s.batchedShare * 100)} % (spec §10: >0 hints at interpolated timestamps)")
                        }
                    }
                }
            }
            lastMetrics?.let { m ->
                item {
                    Card {
                        Column(Modifier.padding(12.dp)) {
                            Text("Last attempt (uncalibrated k)", style = MaterialTheme.typography.titleSmall)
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
            items(store.sessions()) { session ->
                Card {
                    Row(
                        Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${session.id}  (${session.attemptCount} attempts)")
                        TextButton(onClick = {
                            if (session.attemptCount > 0) {
                                shareCsv(context, store.attemptCsvPath(session.id, session.attemptCount - 1))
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
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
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
```

Adjust the FileProvider authority string and share helper to match exactly what `SensorDebugScreen.kt:249-257` already does (reuse its helper if it is accessible; otherwise keep this local copy consistent with it).

- [ ] **Step 3: Wire navigation + settings entry + FileProvider paths**

- `NavGraph.kt`: add `composable("spiroLab") { SpirometryLabScreen(onBack = { navController.popBackStack() }) }` next to the existing `composable("debug")` entry, and thread the navigation callback the same way the existing "Sensor debug" link is threaded into `SettingsScreen`.
- `SettingsScreen.kt`: duplicate the existing Developer-section "Sensor debug" row with label **"Spirometry lab"** navigating to `"spiroLab"` (keep it inside the same `BuildConfig.DEBUG` guard).
- `res/xml/file_paths.xml`: verify the existing `<files-path>` covers `filesDir` subdirectories (a `path="."` entry does). If it is scoped narrowly, add `<files-path name="spirometry" path="spirometry/"/>`.

- [ ] **Step 4: Build + install + manual smoke test**

Run: `./gradlew :androidApp:installDebug`
On the device/emulator: Settings → Developer → Spirometry lab → Record attempt → blow (or use force-mock) → Stop attempt.
Expected: sampling card shows a plausible rate (real device: compare against the spec's ~40 Hz claim — this answers spec §10 open point 1), metrics card renders, session appears in the list, Share exports a CSV whose header is `timestamp_ns,pressure_hpa`.

- [ ] **Step 5: Document in CLAUDE.md**

Append to the Architecture section of `CLAUDE.md`:

```markdown
### Spirometry (measurement mode, in progress)

Standalone measurement mode (spec: docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf) — deliberately NOT an `ExerciseType`. Three layers under `shared/.../spirometry/`: `capture/` (ring buffer over sensor-hub `timestampNs`, no computation), `store/` (`SpirometrySessionStore` persists raw attempt CSVs + versioned JSON metadata under `filesDir/spirometry/`), `analysis/` (pure, versioned via `SPIRO_ANALYSIS_VERSION`; runs on stored data only — FVC/FEV1/PEF/FEF25-75/FET/BEV, quality checks, session evaluation). Android dev entry point: Settings → Developer → Spirometry lab. Volume conversion uses the uncalibrated `DEFAULT_K_L_PER_HPA` until the Phase-4 calibration mode exists. Health data stays local (DSGVO Art. 9) — do not sync via Supabase.
```

- [ ] **Step 6: Run full test suite + commit**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug`
Expected: PASS

```bash
git add androidApp/src shared/src CLAUDE.md docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf docs/superpowers/plans/2026-09-16-spirometry-mode-phase1-data-and-analysis.md
git commit -m "feat(spiro): Android spirometry lab screen with capture, storage and analysis

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```
