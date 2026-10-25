# Spirometry Phase 2 — Guided Measurement Flow — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A study-ready guided spirometry session on Android — the 8-phase signal-driven flow of spec §3, operated entirely from inside the closed box (§4), conducting a full §5 session (≥ 3 acceptable attempts, 30 s pauses, max 8) on top of the existing Phase 1 capture/store/analysis stack.

**Architecture:** A pure, sample-driven `GuidedAttemptMachine` (per-attempt phases P1–P6) and `GuidedSessionConductor` (session loop, persistence, analysis, evaluation) live in `shared/commonMain/.../spirometry/guided/` — no coroutines, no platform imports; `onSample(SpiroSample): List<PromptEvent>` is the whole API, so every transition is unit-testable with synthetic traces. The Android shell (`GuidedMeasurementScreen`, `PromptPlayer`, `SpiroSessionService`) renders state, plays prompt events (native TTS/tones/haptics), and does the §4 plumbing (keep-screen-on, immersive, pinning, foreground service).

**Tech Stack:** Kotlin Multiplatform (Kotlin 2.1.20), kotlinx-serialization-json, Compose (Android screen), android.speech.tts.TextToSpeech, JUnit/kotlin.test in commonTest.

**Spec:** `docs/superpowers/specs/2026-09-29-spirometry-phase2-guided-flow-design.md` (design, approved) which implements §3/§4/§5 of `docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf` (German; "§n" references).

## Global Constraints

- Kotlin 2.1.20 / Compose MP 1.7.3 / JDK 21 / Android minSdk 26, compileSdk 36 — do not bump (`gradle/libs.versions.toml`).
- `kotlin.math` only in commonMain; no JVM-only APIs (`Math.*` breaks iOS).
- **No new `expect`/`actual`** — `:shared` has a build-time `jvm("desktop")` target that would need actuals. Plain interfaces/classes only.
- All timing in shared code derives from `SpiroSample.timestampNs` (sample-driven), never a system clock; wall-clock epoch ms enters only via an injected `nowEpochMs: () -> Long`.
- Analysis stays offline-only (spec §7): the machine's live detections drive UI transitions and the analyzer *window hint* only — never reported numbers.
- Raw samples of every attempt are persisted, including rejected/aborted ones (spec §5).
- German user-facing strings: the §3 announcements are copied verbatim in Task 1 (`GuidedPromptsDe`); §5 feedback strings already exist (`feedbackDe`). Do not rephrase.
- Session limits come from the existing `SessionEvaluator` constants (`MIN_ACCEPTABLE = 3`, `MAX_ATTEMPTS = 8`, `REPRO_TOLERANCE_L = 0.150`, `MIN_PAUSE_S = 30`) — reference them, don't redefine.
- Health data local-only (§9 / DSGVO Art. 9): nothing spirometry-related touches Supabase.
- Tuning constants (thresholds, hold times) live in `GuidedTuning` — adjusting a value after box experiments is expected and is not a design change.
- Commit messages end with:
  `Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>`

## Review Focus

Spec-implied failure modes; each line's test is pinned to the owning task:

1. **Sensor stream stalls mid-attempt** (sensor hub hiccup, app backgrounded): the sample-driven machine simply freezes — it must survive a large timestamp gap without crashing or corrupting state (test: Task 5), and the screen shows a "Keine Sensordaten" notice after 1.5 s without samples (Task 14, manual check).
2. **User never starts the forced exhale** in P5 (confused, gave up): the machine must time out to `Aborted` instead of trapping the user in the box forever (test: Task 5).
3. **Box opened mid-exhale** (pressure step down to ambient): the exhale must end cleanly via the live plateau path, attempt persisted, offline quality logic judges it (test: Task 5).
4. **Legacy Phase 1 metadata** without the new `guided`/`exhaleStartNs`/`exhaleEndNs` fields must still decode, and new metadata must round-trip (test: Task 8).
5. **External interruption mid-attempt** (phone call, `onStop`): `abortAttempt()` must persist the partial attempt as a guided, rejected attempt and land the session in a resumable state (test: Task 10).

## Out of scope — later phases

- Flow-volume-loop overlays, volume-time chart, trend views (Phase 3, §6). P5 draws only a minimal live line.
- Calibration mode, person data, BTPS (Phase 4, §8/§2).
- iOS shell (machine is commonMain and iOS-ready; the Swift screen comes with iOS capture parity in Phase 4).

---

### Task 1: Guided models + German prompt strings

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedModels.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedPromptsDeTest.kt`

**Interfaces:**
- Produces (used by every later task):

```kotlin
enum class PromptPolicy { ContinuousCoaching, PausesOnly }
enum class ToneKind { Countdown, Start, Confirm, Encourage }
enum class HapticKind { Confirm }

sealed interface PromptEvent {
    data class Say(val textDe: String) : PromptEvent
    data class Tone(val kind: ToneKind) : PromptEvent
    data class Haptic(val kind: HapticKind) : PromptEvent
}

object GuidedPromptsDe { /* constants, see Step 3 */ }
object GuidedTuning { /* constants, see Step 3 */ }
```

- [ ] **Step 1: Write the failing test** — the §3 announcements must be verbatim:

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals

class GuidedPromptsDeTest {
    @Test
    fun spec3AnnouncementsAreVerbatim() {
        assertEquals("Atmen Sie ruhig und normal weiter.", GuidedPromptsDe.TIDAL)
        assertEquals("Jetzt so tief einatmen wie möglich.", GuidedPromptsDe.MAX_INHALE)
        assertEquals("Ausstoßen! Weiter! Weiter!", GuidedPromptsDe.EXHALE)
        assertEquals("Weiter! Weiter!", GuidedPromptsDe.EXHALE_MORE)
        assertEquals("Sie können normal weiteratmen.", GuidedPromptsDe.RECOVERY)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedPromptsDeTest`
Expected: FAIL — package doesn't exist.

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

enum class PromptPolicy { ContinuousCoaching, PausesOnly }
enum class ToneKind { Countdown, Start, Confirm, Encourage }
enum class HapticKind { Confirm }

/** Emitted by the machine as data; platforms render (TTS / ToneGenerator / Vibrator). */
sealed interface PromptEvent {
    data class Say(val textDe: String) : PromptEvent
    data class Tone(val kind: ToneKind) : PromptEvent
    data class Haptic(val kind: HapticKind) : PromptEvent
}

/** All user-facing German strings of the guided flow. §3 announcements verbatim. */
object GuidedPromptsDe {
    const val PREPARATION =
        "Aufrecht hinsetzen, das Mundstück fest mit den Lippen umschließen, Box schließen. " +
            "Beim forcierten Manöver kann Schwindel auftreten."
    const val READY = "Zum Starten anhaltend in das Mundstück ausatmen."
    const val ZEROING = "Ruhig bleiben — Nullabgleich läuft."
    const val TIDAL = "Atmen Sie ruhig und normal weiter."          // §3 P3, verbatim
    const val MAX_INHALE = "Jetzt so tief einatmen wie möglich."     // §3 P4, verbatim
    const val EXHALE = "Ausstoßen! Weiter! Weiter!"                  // §3 P5, verbatim
    const val EXHALE_MORE = "Weiter! Weiter!"                        // §3 P5 repeat, verbatim
    const val RECOVERY = "Sie können normal weiteratmen."            // §3 P6, verbatim
    const val PAUSE = "Kurze Pause — gleich geht es weiter."
    const val UNANALYZABLE = "Der Versuch konnte nicht ausgewertet werden. Bitte wiederholen."
    const val STOP_LIMIT = "Maximal acht Versuche pro Sitzung erreicht — bitte für heute beenden."
    const val STOP_USER = "Sitzung abgebrochen."
}

/** Tuning constants — expect adjustment after the §10 box experiments. */
object GuidedTuning {
    const val REF_PEAK_FALLBACK_HPA = 5.0     // until the first session stores a real peak
    const val GESTURE_FRACTION = 0.25         // §4: 20–30 % of measurement pressure
    const val GESTURE_HOLD_S = 2.0            // §4: 2 s sustained overpressure
    const val GESTURE_DRAIN_PER_S = 0.5       // §4: bar drains gradually (empty in 2 s)
    const val GESTURE_EMA_TAU_S = 20.0        // slow ambient-tracking baseline
    const val ZEROING_S = 2.0                 // §3 P2
    const val ZERO_TOLERANCE_FRACTION = 0.05  // "quiet" = within this fraction of refPeak
    const val TIDAL_FRACTION = 0.04           // breath-cycle detection threshold
    const val TIDAL_CYCLES = 3                // §3 P3: 3–4 Atemzüge
    const val INHALE_DROP_FRACTION = 0.10     // minimum depth below baseline to count
    const val INHALE_TOL_FRACTION = 0.02      // "still falling" tolerance
    const val INHALE_PLATEAU_S = 0.4          // §3 P4: Plateau im Signal
    const val EXHALE_START_FRACTION = 0.10    // overpressure marking exhale onset
    const val EXHALE_WAIT_TIMEOUT_S = 8.0     // P5 without any exhale -> abort
    const val ENCOURAGE_INTERVAL_S = 1.5      // §3 P5: Ansporn alle 1,5 s
    const val EXHALE_MAX_S = 12.0             // hard cap; plateau is the normal end
    const val RECOVERY_S = 5.0                // §3 P6
    const val EXHALE_WINDOW_LEAD_S = 0.5      // analyzer window starts this early
    const val STALL_NOTICE_S = 1.5            // screen shows notice after this w/o samples
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedPromptsDeTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided-flow models, tuning constants and verbatim German prompts

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 2: GuidedTraceBuilder test utility

**Files:**
- Create: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedTraceBuilder.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedTraceBuilderTest.kt`

**Interfaces:**
- Consumes: `SpiroSample`, `SyntheticManoeuvre` (Phase 1 test util, package `com.bluewinglabs.sensorapp.spirometry.analysis`).
- Produces: fluent builder for guided-session pressure traces at 40 Hz. Every machine/conductor test uses it.

```kotlin
class GuidedTraceBuilder(baselineHpa: Double = 1000.0, dtS: Double = 0.025, t0S: Double = 0.0) {
    fun quiet(durationS: Double): GuidedTraceBuilder
    fun overpressure(durationS: Double, hpa: Double): GuidedTraceBuilder
    fun tidal(cycles: Int, amplitudeHpa: Double, periodS: Double = 4.0): GuidedTraceBuilder
    fun inhale(depthHpa: Double, fallS: Double = 1.0, holdS: Double = 0.8): GuidedTraceBuilder
    fun forcedExhale(fvcL: Double = 4.0, pefLs: Double = 8.0, durationS: Double = 8.0): GuidedTraceBuilder
    fun build(): List<SpiroSample>
}
```

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuidedTraceBuilderTest {
    @Test
    fun timestampsAreMonotonicAt40Hz() {
        val t = GuidedTraceBuilder().quiet(1.0).overpressure(0.5, 120.0).build()
        assertEquals(60, t.size)  // 1.5 s at 40 Hz
        assertTrue(t.zipWithNext().all { (a, b) -> b.timestampNs - a.timestampNs == 25_000_000L })
        assertEquals(1000.0, t.first().pressureHpa, 1e-9)
        assertEquals(1120.0, t.last().pressureHpa, 1e-9)
    }

    @Test
    fun tidalOscillatesAroundBaseline() {
        val t = GuidedTraceBuilder().tidal(2, 30.0).build()
        assertTrue(t.any { it.pressureHpa > 1020.0 } && t.any { it.pressureHpa < 980.0 })
    }

    @Test
    fun t0OffsetsTimestamps() {
        val t = GuidedTraceBuilder(t0S = 100.0).quiet(0.1).build()
        assertTrue(t.first().timestampNs >= 100_000_000_000L)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedTraceBuilderTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.SyntheticManoeuvre
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.PI
import kotlin.math.sin

/** Builds 40 Hz guided-session pressure traces segment by segment. Test-only. */
class GuidedTraceBuilder(
    private val baselineHpa: Double = 1000.0,
    private val dtS: Double = 0.025,
    t0S: Double = 0.0,
) {
    private val samples = mutableListOf<SpiroSample>()
    private var tS = t0S

    private fun add(pressure: Double) {
        samples += SpiroSample((tS * 1e9).toLong(), pressure)
        tS += dtS
    }

    private fun segment(durationS: Double, pressureAt: (teS: Double) -> Double) = apply {
        var te = 0.0
        while (te < durationS) { add(pressureAt(te)); te += dtS }
    }

    fun quiet(durationS: Double) = segment(durationS) { baselineHpa }

    fun overpressure(durationS: Double, hpa: Double) = segment(durationS) { baselineHpa + hpa }

    fun tidal(cycles: Int, amplitudeHpa: Double, periodS: Double = 4.0) =
        segment(cycles * periodS) { te -> baselineHpa + amplitudeHpa * sin(2 * PI * te / periodS) }

    fun inhale(depthHpa: Double, fallS: Double = 1.0, holdS: Double = 0.8) =
        segment(fallS + holdS) { te ->
            if (te < fallS) baselineHpa - depthHpa * (te / fallS) else baselineHpa - depthHpa
        }

    /** Forced exhale using the Phase 1 synthetic blow (k = 0.01 L/hPa -> 4 L peaks at +400 hPa). */
    fun forcedExhale(fvcL: Double = 4.0, pefLs: Double = 8.0, durationS: Double = 8.0) =
        segment(durationS) { te ->
            baselineHpa + SyntheticManoeuvre.volumeAt(te, fvcL, pefLs, 0.08) / 0.01
        }

    fun build(): List<SpiroSample> = samples.toList()
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedTraceBuilderTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "test(spiro): synthetic guided-session trace builder

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 3: StartGestureDetector

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/StartGestureDetector.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/StartGestureDetectorTest.kt`

**Interfaces:**
- Produces: the §4 blow-to-start/abort gesture. `progress` is `0.0..1.0` for the UI bar.

```kotlin
class StartGestureDetector(private val thresholdHpa: Double) {
    var progress: Double  // read-only outside
    fun onSample(timestampNs: Long, pressureHpa: Double): Boolean  // true once complete
    fun reset()
}
```

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartGestureDetectorTest {
    private fun feed(d: StartGestureDetector, trace: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>): Boolean {
        var done = false
        trace.forEach { if (d.onSample(it.timestampNs, it.pressureHpa)) done = true }
        return done
    }

    @Test
    fun completesAfterSustainedOverpressure() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        val trace = GuidedTraceBuilder().quiet(0.5).overpressure(2.2, 150.0).build()
        assertTrue(feed(d, trace))
    }

    @Test
    fun neverCompletesBelowThreshold() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        val trace = GuidedTraceBuilder().overpressure(3.0, 50.0).build()
        assertFalse(feed(d, trace))
        assertEquals(0.0, d.progress, 1e-9)
    }

    @Test
    fun drainsGraduallyOnInterruption() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        feed(d, GuidedTraceBuilder().quiet(0.2).overpressure(1.0, 150.0).build())
        val afterBlow = d.progress
        assertTrue(afterBlow > 0.4, "half the hold should fill ~half the bar, got $afterBlow")
        feed(d, GuidedTraceBuilder(t0S = 1.2).quiet(0.5).build())
        assertTrue(d.progress < afterBlow && d.progress > 0.0, "should drain gradually, got ${d.progress}")
    }

    @Test
    fun resetClearsProgress() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        feed(d, GuidedTraceBuilder().overpressure(1.0, 150.0).build())
        d.reset()
        assertEquals(0.0, d.progress, 1e-9)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.StartGestureDetectorTest`
Expected: FAIL

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.math.max
import kotlin.math.min

/**
 * §4 blow-to-start / abort gesture: sustained overpressure fills a bar over
 * [GuidedTuning.GESTURE_HOLD_S]; interruptions drain it gradually instead of
 * resetting. Overpressure is measured against a slow EMA baseline that tracks
 * ambient drift but not the blow itself.
 */
class StartGestureDetector(private val thresholdHpa: Double) {
    var progress: Double = 0.0
        private set
    private var lastNs: Long = -1L
    private var emaBaseline: Double? = null

    fun onSample(timestampNs: Long, pressureHpa: Double): Boolean {
        val base = emaBaseline ?: pressureHpa.also { emaBaseline = it }
        val dtS = if (lastNs < 0) 0.0 else (timestampNs - lastNs) / 1e9
        lastNs = timestampNs
        emaBaseline = base + (pressureHpa - base) * min(1.0, dtS / GuidedTuning.GESTURE_EMA_TAU_S)
        progress = if (pressureHpa - base > thresholdHpa) {
            min(1.0, progress + dtS / GuidedTuning.GESTURE_HOLD_S)
        } else {
            max(0.0, progress - dtS * GuidedTuning.GESTURE_DRAIN_PER_S)
        }
        return progress >= 1.0
    }

    fun reset() {
        progress = 0.0
        lastNs = -1L
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.StartGestureDetectorTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): blow-to-start gesture detector with gradual drain

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 4: GuidedAttemptMachine — Ready → Zeroing → Tidal

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAttemptMachine.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAttemptMachineTest.kt`

**Interfaces:**
- Consumes: `StartGestureDetector` (Task 3), `SpiroCaptureBuffer`/`SpiroSample` (Phase 1), models (Task 1).
- Produces (Tasks 5/6 extend the same file; Tasks 9/10 consume):

```kotlin
data class AttemptResult(
    val samples: List<SpiroSample>,
    val zeroBaselineHpa: Double,
    val exhaleStartNs: Long?,
    val exhaleEndNs: Long?,
    val peakOverpressureHpa: Double,
)

class GuidedAttemptMachine(policy: PromptPolicy, referencePeakHpa: Double? = null) {
    sealed interface Phase {
        data class Ready(val progress: Double) : Phase
        data class Zeroing(val progress: Double) : Phase
        data class Tidal(val cycles: Int) : Phase
        data object MaxInhale : Phase
        data class ForcedExhale(val sinceStartS: Double) : Phase
        data class Recovery(val remainingS: Double) : Phase
        data object Done : Phase
        data object Aborted : Phase
    }
    var phase: Phase              // read-only outside
    var result: AttemptResult?    // set when Done/Aborted
    val instructionDe: String     // current on-screen text (§4: all announcements visible)
    fun onSample(s: SpiroSample): List<PromptEvent>
    fun snapshotResult(): AttemptResult   // for external abort (Task 5)
}
```

- [ ] **Step 1: Write the failing test** (tests use `referencePeakHpa = 400.0`, matching the synthetic blow's +400 hPa scale; thresholds derive from it: gesture 100 hPa, zero-quiet 20 hPa, tidal 16 hPa, inhale drop 40 hPa)

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GuidedAttemptMachineTest {

    private fun machine(policy: PromptPolicy = PromptPolicy.ContinuousCoaching) =
        GuidedAttemptMachine(policy, referencePeakHpa = 400.0)

    private fun feed(m: GuidedAttemptMachine, trace: List<SpiroSample>): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        trace.forEach { events += m.onSample(it) }
        return events
    }

    @Test
    fun startGestureLeadsToZeroingWithConfirm() {
        val m = machine()
        val events = feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.3, 120.0).build())
        assertIs<GuidedAttemptMachine.Phase.Zeroing>(m.phase)
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Confirm)))
        assertTrue(events.contains(PromptEvent.Haptic(HapticKind.Confirm)))
    }

    @Test
    fun zeroingRestartsUntilQuietThenReachesTidal() {
        val m = machine()
        // Gesture blow bleeds into zeroing; only after the quiet segment can 2 s complete.
        val events = feed(
            m,
            GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0).build(),
        )
        assertIs<GuidedAttemptMachine.Phase.Tidal>(m.phase)
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Start)))
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.TIDAL)))
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Countdown)))
    }

    @Test
    fun threeTidalCyclesReachMaxInhale() {
        val m = machine()
        val events = feed(
            m,
            GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
                .tidal(3, 30.0).quiet(0.5).build(),
        )
        assertEquals(GuidedAttemptMachine.Phase.MaxInhale, m.phase)
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.MAX_INHALE)))
    }

    @Test
    fun instructionTextFollowsPhase() {
        val m = machine()
        assertEquals(GuidedPromptsDe.READY, m.instructionDe)
        feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.3, 120.0).build())
        assertEquals(GuidedPromptsDe.ZEROING, m.instructionDe)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachineTest`
Expected: FAIL — class doesn't exist.

- [ ] **Step 3: Implement** (full file; the P4–P6 branches are stubs completed in Task 5)

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroCaptureBuffer
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

data class AttemptResult(
    val samples: List<SpiroSample>,
    val zeroBaselineHpa: Double,
    val exhaleStartNs: Long?,
    val exhaleEndNs: Long?,
    val peakOverpressureHpa: Double,
)

/**
 * One guided manoeuvre, spec §3 P1–P6, driven purely by samples. All timing
 * derives from SpiroSample.timestampNs. onSample returns the prompt events
 * the platform should render for this step.
 */
class GuidedAttemptMachine(
    private val policy: PromptPolicy,
    referencePeakHpa: Double? = null,
) {
    sealed interface Phase {
        data class Ready(val progress: Double) : Phase
        data class Zeroing(val progress: Double) : Phase
        data class Tidal(val cycles: Int) : Phase
        data object MaxInhale : Phase
        data class ForcedExhale(val sinceStartS: Double) : Phase
        data class Recovery(val remainingS: Double) : Phase
        data object Done : Phase
        data object Aborted : Phase
    }

    private val refPeak = referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA
    private val capture = SpiroCaptureBuffer()
    private val startGesture = StartGestureDetector(GuidedTuning.GESTURE_FRACTION * refPeak)
    private val abortGesture = StartGestureDetector(GuidedTuning.GESTURE_FRACTION * refPeak)

    var phase: Phase = Phase.Ready(0.0)
        private set
    var result: AttemptResult? = null
        private set

    val instructionDe: String
        get() = when (phase) {
            is Phase.Ready -> GuidedPromptsDe.READY
            is Phase.Zeroing -> GuidedPromptsDe.ZEROING
            is Phase.Tidal -> GuidedPromptsDe.TIDAL
            Phase.MaxInhale -> GuidedPromptsDe.MAX_INHALE
            is Phase.ForcedExhale -> GuidedPromptsDe.EXHALE
            is Phase.Recovery -> GuidedPromptsDe.RECOVERY
            Phase.Done, Phase.Aborted -> ""
        }

    // Zeroing
    private var zeroStartNs = -1L
    private val zeroWindow = mutableListOf<Double>()
    private var zeroBaseline = 0.0
    private var lastCountdownSecond = 0

    // Tidal
    private var cycles = 0
    private var tidalSide = 0

    // MaxInhale / ForcedExhale / Recovery state — used from Task 5 on
    private var inhaleMin = Double.MAX_VALUE
    private var inhaleMinNs = -1L
    private var exhaleEnteredNs = -1L
    private var exhaleStartNs: Long? = null
    private var exhaleEndNs: Long? = null
    private var lastEncourageNs = -1L
    private var peakOverpressure = 0.0
    private val plateauWindow = ArrayDeque<SpiroSample>()
    private var recoveryEnteredNs = -1L

    fun snapshotResult(): AttemptResult = AttemptResult(
        samples = capture.snapshot(),
        zeroBaselineHpa = if (zeroWindow.isNotEmpty() || zeroBaseline != 0.0) zeroBaseline
        else capture.snapshot().firstOrNull()?.pressureHpa ?: 0.0,
        exhaleStartNs = exhaleStartNs,
        exhaleEndNs = exhaleEndNs,
        peakOverpressureHpa = peakOverpressure,
    )

    fun onSample(s: SpiroSample): List<PromptEvent> {
        capture.add(s)
        val events = mutableListOf<PromptEvent>()
        when (val p = phase) {
            is Phase.Ready -> stepReady(s, events)
            is Phase.Zeroing -> stepZeroing(s, events)
            is Phase.Tidal -> stepTidal(s, events)
            Phase.MaxInhale -> stepMaxInhale(s, events)
            is Phase.ForcedExhale -> stepForcedExhale(s, events)
            is Phase.Recovery -> stepRecovery(s, events)
            Phase.Done, Phase.Aborted -> Unit
        }
        return events
    }

    private fun stepReady(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (startGesture.onSample(s.timestampNs, s.pressureHpa)) {
            phase = Phase.Zeroing(0.0)
            zeroStartNs = s.timestampNs
            zeroWindow.clear()
            lastCountdownSecond = 0
            events += PromptEvent.Tone(ToneKind.Confirm)
            events += PromptEvent.Haptic(HapticKind.Confirm)
        } else {
            phase = Phase.Ready(startGesture.progress)
        }
    }

    private fun stepZeroing(s: SpiroSample, events: MutableList<PromptEvent>) {
        val quietTolerance = GuidedTuning.ZERO_TOLERANCE_FRACTION * refPeak
        if (zeroWindow.isNotEmpty() &&
            kotlin.math.abs(s.pressureHpa - zeroWindow.average()) > quietTolerance
        ) {
            zeroWindow.clear()
            zeroStartNs = s.timestampNs
            lastCountdownSecond = 0
        }
        zeroWindow += s.pressureHpa
        val elapsedS = (s.timestampNs - zeroStartNs) / 1e9
        val second = elapsedS.toInt()
        if (second > lastCountdownSecond) {
            lastCountdownSecond = second
            events += PromptEvent.Tone(ToneKind.Countdown)
        }
        if (elapsedS >= GuidedTuning.ZEROING_S) {
            zeroBaseline = zeroWindow.average()
            cycles = 0
            tidalSide = 0
            phase = Phase.Tidal(0)
            events += PromptEvent.Tone(ToneKind.Start)
            events += PromptEvent.Say(GuidedPromptsDe.TIDAL)
        } else {
            phase = Phase.Zeroing(elapsedS / GuidedTuning.ZEROING_S)
        }
    }

    private fun stepTidal(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (abortGesture.onSample(s.timestampNs, s.pressureHpa)) { abort(); return }
        val d = s.pressureHpa - zeroBaseline
        val thr = GuidedTuning.TIDAL_FRACTION * refPeak
        if (d > thr) tidalSide = 1
        if (d < -thr && tidalSide == 1) {
            cycles++
            tidalSide = -1
        }
        if (cycles >= GuidedTuning.TIDAL_CYCLES) {
            inhaleMin = Double.MAX_VALUE
            inhaleMinNs = -1L
            phase = Phase.MaxInhale
            events += PromptEvent.Say(GuidedPromptsDe.MAX_INHALE)
        } else {
            phase = Phase.Tidal(cycles)
        }
    }

    // Completed in Task 5:
    private fun stepMaxInhale(s: SpiroSample, events: MutableList<PromptEvent>) {}
    private fun stepForcedExhale(s: SpiroSample, events: MutableList<PromptEvent>) {}
    private fun stepRecovery(s: SpiroSample, events: MutableList<PromptEvent>) {}

    private fun abort() {
        result = snapshotResult()
        phase = Phase.Aborted
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachineTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided attempt machine — start gesture, zeroing, tidal phases

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 5: GuidedAttemptMachine — MaxInhale → ForcedExhale → Recovery → Done

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAttemptMachine.kt` (fill the three stub methods)
- Test: extend `GuidedAttemptMachineTest.kt`

**Interfaces:**
- Produces: completed machine — `Phase.Done` with `result` carrying the exhale window; `Phase.Aborted` on the P5 wait-timeout. Consumed by Tasks 6/9/10.

- [ ] **Step 1: Write the failing tests** (add to `GuidedAttemptMachineTest`; a shared helper trace reaches P4)

```kotlin
    // Reaches MaxInhale, then continues per-test.
    private fun toInhale() = GuidedTraceBuilder()
        .quiet(0.5).overpressure(2.5, 120.0).quiet(3.0).tidal(3, 30.0).quiet(0.3)

    @Test
    fun fullHappyPathEndsInDoneWithExhaleWindow() {
        val m = machine()
        feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        val r = assertNotNull(m.result)
        assertNotNull(r.exhaleStartNs)
        assertNotNull(r.exhaleEndNs)
        assertTrue(r.exhaleEndNs!! > r.exhaleStartNs!!)
        assertTrue(r.peakOverpressureHpa > 300.0, "peak ~400 hPa, got ${r.peakOverpressureHpa}")
        assertTrue(r.samples.size > 500)
    }

    @Test
    fun exhaleNeverStartedTimesOutToAborted() {
        val m = machine()
        feed(m, toInhale().inhale(60.0).quiet(9.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Aborted, m.phase)
        assertNotNull(m.result)  // partial samples still available for persistence
    }

    @Test
    fun boxOpenedMidExhaleEndsAttemptCleanly() {
        val m = machine()
        // Blow 2 s, then pressure steps to ambient (box opened).
        feed(m, toInhale().inhale(60.0).forcedExhale(durationS = 2.0).quiet(3.0).quiet(6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        assertNotNull(m.result?.exhaleEndNs)
    }

    @Test
    fun timestampGapDoesNotCrashOrCorrupt() {
        val m = machine()
        val part1 = toInhale().build()
        feed(m, part1)
        // 3 s gap, then continue normally.
        val t0 = part1.last().timestampNs / 1e9 + 3.0
        feed(m, GuidedTraceBuilder(t0S = t0).inhale(60.0).forcedExhale().quiet(6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
    }

    @Test
    fun continuousPolicyEncouragesWithSpeechEvery1500ms() {
        val m = machine(PromptPolicy.ContinuousCoaching)
        val events = feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        val says = events.count { it == PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE) }
        assertTrue(says >= 2, "expected repeated Weiter! prompts, got $says")
    }
```

(Needed imports: `kotlin.test.assertNotNull`.)

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachineTest`
Expected: new tests FAIL (machine stalls in MaxInhale).

- [ ] **Step 3: Implement** — replace the three stubs:

```kotlin
    private fun stepMaxInhale(s: SpiroSample, events: MutableList<PromptEvent>) {
        if (abortGesture.onSample(s.timestampNs, s.pressureHpa)) { abort(); return }
        if (s.pressureHpa < inhaleMin - GuidedTuning.INHALE_TOL_FRACTION * refPeak) {
            inhaleMin = s.pressureHpa
            inhaleMinNs = s.timestampNs
        }
        val deepEnough = inhaleMin < zeroBaseline - GuidedTuning.INHALE_DROP_FRACTION * refPeak
        val plateau = inhaleMinNs > 0 &&
            (s.timestampNs - inhaleMinNs) / 1e9 >= GuidedTuning.INHALE_PLATEAU_S
        if (deepEnough && plateau) {
            exhaleEnteredNs = s.timestampNs
            exhaleStartNs = null
            exhaleEndNs = null
            lastEncourageNs = s.timestampNs
            peakOverpressure = 0.0
            plateauWindow.clear()
            phase = Phase.ForcedExhale(0.0)
            events += PromptEvent.Say(GuidedPromptsDe.EXHALE)
        }
    }

    private fun stepForcedExhale(s: SpiroSample, events: MutableList<PromptEvent>) {
        val over = s.pressureHpa - zeroBaseline
        if (over > peakOverpressure) peakOverpressure = over

        if (exhaleStartNs == null) {
            if (over > GuidedTuning.EXHALE_START_FRACTION * refPeak) {
                exhaleStartNs = s.timestampNs
            } else if ((s.timestampNs - exhaleEnteredNs) / 1e9 > GuidedTuning.EXHALE_WAIT_TIMEOUT_S) {
                abort()  // Review Focus 2: never trap the user waiting for a blow
                return
            }
        }

        // §3 P5: Ansporn alle 1,5 s — policy decides speech vs tone (design §2).
        if ((s.timestampNs - lastEncourageNs) / 1e9 >= GuidedTuning.ENCOURAGE_INTERVAL_S) {
            lastEncourageNs = s.timestampNs
            events += when (policy) {
                PromptPolicy.ContinuousCoaching -> PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE)
                PromptPolicy.PausesOnly -> PromptEvent.Tone(ToneKind.Encourage)
            }
        }

        val start = exhaleStartNs ?: return
        val sinceStartS = (s.timestampNs - start) / 1e9
        phase = Phase.ForcedExhale(sinceStartS)

        // Live plateau (transition-only, spec §7 layering): overpressure gain
        // across the trailing second below the 25 ml equivalent.
        plateauWindow.addLast(s)
        var oneSecondAgo: SpiroSample? = null
        while (plateauWindow.isNotEmpty() &&
            (s.timestampNs - plateauWindow.first().timestampNs) / 1e9 > 1.0
        ) {
            oneSecondAgo = plateauWindow.removeFirst()
        }
        val liveGainHpa = oneSecondAgo?.let { s.pressureHpa - it.pressureHpa }
        val livePlateauHpa =
            com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzer.PLATEAU_VOLUME_L /
                com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA
        val plateauReached = sinceStartS >= 1.0 && liveGainHpa != null && liveGainHpa < livePlateauHpa
        if (plateauReached || sinceStartS >= GuidedTuning.EXHALE_MAX_S) {
            exhaleEndNs = s.timestampNs
            recoveryEnteredNs = s.timestampNs
            phase = Phase.Recovery(GuidedTuning.RECOVERY_S)
            events += PromptEvent.Say(GuidedPromptsDe.RECOVERY)
        }
    }

    private fun stepRecovery(s: SpiroSample, events: MutableList<PromptEvent>) {
        val remaining = GuidedTuning.RECOVERY_S - (s.timestampNs - recoveryEnteredNs) / 1e9
        if (remaining <= 0.0) {
            result = snapshotResult()
            phase = Phase.Done
        } else {
            phase = Phase.Recovery(remaining)
        }
    }
```

Design note recorded in the code (as the comment above): spec §3 lists "≥ 6 s oder Plateau" as the P5 transition; we end on *plateau or the 12 s cap* rather than cutting at 6.0 s, because §5 defines the plateau as the true end of the manoeuvre and a hard 6 s cut would truncate FVC while air still flows. 6 s remains the §5 *acceptance* minimum, enforced offline by `QualityChecker`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachineTest`
Expected: PASS (all, including Task 4's).

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided attempt machine — inhale, forced exhale, recovery, timeouts

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 6: GuidedAttemptMachine — abort gesture + policy contrast

**Files:**
- Modify: `GuidedAttemptMachine.kt` (abort already wired in Tidal/MaxInhale steps — this task verifies and locks behavior)
- Test: extend `GuidedAttemptMachineTest.kt`

**Interfaces:** none new — behavioral lock for Tasks 9/10 and the screen.

- [ ] **Step 1: Write the failing tests**

```kotlin
    @Test
    fun abortGestureDuringTidalAborts() {
        val m = machine()
        feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
            .tidal(1, 30.0).overpressure(2.5, 150.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Aborted, m.phase)
        assertNotNull(m.result)
    }

    @Test
    fun pausesOnlyPolicyEncouragesWithTonesNotSpeech() {
        val m = machine(PromptPolicy.PausesOnly)
        val events = feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        assertTrue(events.none { it == PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE) })
        assertTrue(events.count { it == PromptEvent.Tone(ToneKind.Encourage) } >= 2)
        // Phase announcements are policy-independent (design §2).
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.EXHALE)))
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.RECOVERY)))
    }
```

- [ ] **Step 2: Run tests**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedAttemptMachineTest`
Expected: `abortGestureDuringTidalAborts` may already PASS (abort was wired in Task 4/5); `pausesOnlyPolicy…` must PASS too. If both pass immediately, that confirms the earlier wiring — still commit the tests as the behavioral lock. If either fails, fix the machine (not the test).

- [ ] **Step 3: Commit**

```bash
git add shared/src
git commit -m "test(spiro): lock abort gesture and PausesOnly prompt policy behaviour

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 7: ManoeuvreAnalyzer exhale-window hint

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/ManoeuvreAnalyzer.kt`
- Test: extend `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/ManoeuvreAnalyzerTest.kt`

**Interfaces:**
- Produces: `ManoeuvreAnalyzer.analyze(series: FlowVolumeSeries, exhaleWindowS: ClosedFloatingPointRange<Double>? = null): SpiroMetrics?` — window bounds PEF search and end-of-exhale search. Default `null` keeps all existing call sites and tests working unchanged. Consumed by Task 9.

- [ ] **Step 1: Write the failing test**

```kotlin
    @Test
    fun windowHintBoundsFetOnNoisyLongRecording() {
        // Slow drift after t=9 s keeps flow above END_FLOW_LS -> unbounded FET runs long.
        val samples = SyntheticManoeuvre.pressureTrace(
            totalS = 20.0,
            mutate = { te, v -> if (te > 8.0) v + (te - 8.0) * 0.05 else v },
        )
        val series = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        val unbounded = assertNotNull(ManoeuvreAnalyzer.analyze(series))
        val bounded = assertNotNull(ManoeuvreAnalyzer.analyze(series, exhaleWindowS = 0.5..9.0))
        assertTrue(unbounded.fetS > 12.0, "drift should inflate unbounded FET, got ${unbounded.fetS}")
        assertTrue(bounded.fetS < 9.0, "window must bound FET, got ${bounded.fetS}")
        assertEquals(unbounded.pefLs, bounded.pefLs, 0.01)
    }
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzerTest`
Expected: FAIL — no such parameter.

- [ ] **Step 3: Implement** — in `analyze`, derive index bounds and use them for the PEF and end-of-exhale searches (everything else unchanged):

```kotlin
    fun analyze(
        series: FlowVolumeSeries,
        exhaleWindowS: ClosedFloatingPointRange<Double>? = null,
    ): SpiroMetrics? {
        val n = series.timeS.size
        if (n < 10) return null
        val lo = exhaleWindowS?.let { w ->
            series.timeS.indices.firstOrNull { series.timeS[it] >= w.start }
        } ?: 0
        val hi = exhaleWindowS?.let { w ->
            series.timeS.indices.lastOrNull { series.timeS[it] <= w.endInclusive }
        } ?: (n - 1)
        if (hi - lo < 10) return null

        var pefIdx = lo
        for (i in lo..hi) if (series.flowLs[i] > series.flowLs[pefIdx]) pefIdx = i
        // ... existing body, with the end-of-exhale search iterating `pefIdx..hi`
        // instead of `pefIdx until n`, and the fallback endIdx being `hi` instead
        // of `n - 1`. FVC/FEV1/BEV/plateau/FEF25-75 logic untouched.
    }
```

(Adapt the concrete loop bounds in the existing implementation; the two search loops are the only lines that change. Keep `PLATEAU_VOLUME_L` and `END_FLOW_LS` public as they are — the machine references `PLATEAU_VOLUME_L`.)

- [ ] **Step 4: Run the full analysis test suite** (regressions matter here)

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.analysis.*"`
Expected: PASS — old tests unchanged, new test green.

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): optional exhale-window hint bounds manoeuvre analysis

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 8: AttemptMeta guided fields + legacy compatibility

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStore.kt` (the `AttemptMeta` data class only)
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/store/AttemptMetaCompatTest.kt`

**Interfaces:**
- Produces: `AttemptMeta` gains `guided: Boolean = false`, `exhaleStartNs: Long? = null`, `exhaleEndNs: Long? = null`. All existing constructor call sites keep compiling (defaults). Consumed by Task 9.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.store

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttemptMetaCompatTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacyPhase1JsonDecodesWithDefaults() {
        // Verbatim shape of a Phase 1 meta file — must keep decoding forever.
        val legacy = """{"index":0,"startedAtEpochMs":1,"sensorSource":"mock",
            "deviceModel":"d","appVersion":"v","analysisVersion":1,
            "calibrationId":null,"calibrationLPerHpa":0.01,
            "baselinePressureHpa":1000.0,"temperatureC":null}""".trimIndent()
        val meta = json.decodeFromString(AttemptMeta.serializer(), legacy)
        assertFalse(meta.guided)
        assertNull(meta.exhaleStartNs)
        assertNull(meta.exhaleEndNs)
    }

    @Test
    fun guidedFieldsRoundTrip() {
        val meta = AttemptMeta(
            index = 1, startedAtEpochMs = 2, sensorSource = "barometer",
            deviceModel = "d", appVersion = "v", analysisVersion = 1,
            guided = true, exhaleStartNs = 10L, exhaleEndNs = 20L,
        )
        val decoded = json.decodeFromString(AttemptMeta.serializer(),
            json.encodeToString(AttemptMeta.serializer(), meta))
        assertTrue(decoded.guided)
        assertEquals(10L, decoded.exhaleStartNs)
        assertEquals(20L, decoded.exhaleEndNs)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.store.AttemptMetaCompatTest`
Expected: FAIL — no such fields.

- [ ] **Step 3: Implement** — append to `AttemptMeta`:

```kotlin
    val guided: Boolean = false,           // recorded via the Phase 2 guided flow
    val exhaleStartNs: Long? = null,       // live-detected manoeuvre window (analysis hint only)
    val exhaleEndNs: Long? = null,
```

- [ ] **Step 4: Run the store test suite**

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.store.*"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided attempt metadata with exhale window, legacy-compatible

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 9: GuidedSessionConductor — attempt lifecycle

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedSessionConductor.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedSessionConductorTest.kt`

**Interfaces:**
- Consumes: machine (Tasks 4–6), `SpirometrySessionStore`/`AttemptMeta` (Task 8), `SignalProcessing.toSeries`, `ManoeuvreAnalyzer.analyze(series, window)` (Task 7), `QualityChecker.check`, `feedbackDe`, `SessionEvaluator`, `SPIRO_ANALYSIS_VERSION`, `DEFAULT_K_L_PER_HPA`.
- Produces (Task 10 extends; the screen consumes):

```kotlin
class GuidedSessionConductor(
    private val store: SpirometrySessionStore,
    private val policy: PromptPolicy,
    private val nowEpochMs: () -> Long,
    private val sensorSource: String,
    private val deviceModel: String,
    private val appVersion: String,
    private var referencePeakHpa: Double? = null,
    private val onReferencePeak: (Double) -> Unit = {},
) {
    data class AttemptOutcome(val index: Int, val metrics: SpiroMetrics?, val quality: AttemptQuality?)
    sealed interface SessionPhase {
        data object Preparation : SessionPhase
        data class InAttempt(val attemptIndex: Int, val phase: GuidedAttemptMachine.Phase, val instructionDe: String) : SessionPhase
        data class Feedback(val attemptIndex: Int, val metrics: SpiroMetrics?, val quality: AttemptQuality?, val feedbackDe: List<String>, val evaluation: SessionEvaluation) : SessionPhase
        data class Pause(val remainingS: Int) : SessionPhase
        data class Complete(val evaluation: SessionEvaluation, val outcomes: List<AttemptOutcome>) : SessionPhase
        data class Stopped(val messageDe: String, val outcomes: List<AttemptOutcome>) : SessionPhase
    }
    var phase: SessionPhase           // read-only outside
    val sessionId: String?            // set after the first persisted attempt
    fun confirmPreparation()
    fun confirmFeedback()             // Task 10
    fun abortAttempt()                // Task 10
    fun onSample(s: SpiroSample): List<PromptEvent>
}
```

- [ ] **Step 1: Write the failing test** (with an in-file fake IO, same pattern as `SpirometrySessionStoreTest`)

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.SpiroFileIo
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class FakeSpiroFileIo : SpiroFileIo {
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

class GuidedSessionConductorTest {

    internal fun conductor(
        io: FakeSpiroFileIo = FakeSpiroFileIo(),
        onRefPeak: (Double) -> Unit = {},
    ) = GuidedSessionConductor(
        store = SpirometrySessionStore(io),
        policy = PromptPolicy.ContinuousCoaching,
        nowEpochMs = { 1_000L },
        sensorSource = "mock",
        deviceModel = "test",
        appVersion = "dev",
        referencePeakHpa = 400.0,
        onReferencePeak = onRefPeak,
    )

    internal fun happyAttemptTrace(t0S: Double = 0.0): List<SpiroSample> =
        GuidedTraceBuilder(t0S = t0S)
            .quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
            .tidal(3, 30.0).quiet(0.3).inhale(60.0).forcedExhale().quiet(6.0)
            .build()

    internal fun feed(c: GuidedSessionConductor, trace: List<SpiroSample>) =
        trace.flatMap { c.onSample(it) }

    @Test
    fun preparationIgnoresSamplesUntilConfirmed() {
        val c = conductor()
        feed(c, happyAttemptTrace())
        assertIs<GuidedSessionConductor.SessionPhase.Preparation>(c.phase)
        c.confirmPreparation()
        assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
    }

    @Test
    fun completedAttemptIsPersistedAnalyzedAndFedBack() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        feed(c, happyAttemptTrace())
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertNotNull(fb.metrics, "happy attempt must analyze")
        assertNotNull(fb.quality)
        val sid = assertNotNull(c.sessionId)
        assertTrue(io.files.containsKey("$sid/attempt-0.csv"))
        val metaJson = assertNotNull(io.files["$sid/attempt-0.meta.json"])
        assertTrue("\"guided\":true" in metaJson.replace(" ", ""))
        assertTrue("exhaleStartNs" in metaJson)
    }

    @Test
    fun referencePeakReportedForAcceptableAttempt() {
        var reported = 0.0
        val c = conductor(onRefPeak = { reported = it })
        c.confirmPreparation()
        feed(c, happyAttemptTrace())
        assertTrue(reported > 300.0, "peak ~400 hPa should be reported, got $reported")
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedSessionConductorTest`
Expected: FAIL — class doesn't exist.

- [ ] **Step 3: Implement**

```kotlin
package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.AttemptQuality
import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA
import com.bluewinglabs.sensorapp.spirometry.analysis.ManoeuvreAnalyzer
import com.bluewinglabs.sensorapp.spirometry.analysis.QualityChecker
import com.bluewinglabs.sensorapp.spirometry.analysis.SPIRO_ANALYSIS_VERSION
import com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluation
import com.bluewinglabs.sensorapp.spirometry.analysis.SessionEvaluator
import com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessing
import com.bluewinglabs.sensorapp.spirometry.analysis.SpiroMetrics
import com.bluewinglabs.sensorapp.spirometry.analysis.feedbackDe
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.AttemptMeta
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore

/** Conducts a full §5 session above per-attempt machines. Sample-driven like the machine. */
class GuidedSessionConductor(
    private val store: SpirometrySessionStore,
    private val policy: PromptPolicy,
    private val nowEpochMs: () -> Long,
    private val sensorSource: String,
    private val deviceModel: String,
    private val appVersion: String,
    private var referencePeakHpa: Double? = null,
    private val onReferencePeak: (Double) -> Unit = {},
) {
    data class AttemptOutcome(val index: Int, val metrics: SpiroMetrics?, val quality: AttemptQuality?)

    sealed interface SessionPhase {
        data object Preparation : SessionPhase
        data class InAttempt(
            val attemptIndex: Int,
            val phase: GuidedAttemptMachine.Phase,
            val instructionDe: String,
        ) : SessionPhase
        data class Feedback(
            val attemptIndex: Int,
            val metrics: SpiroMetrics?,
            val quality: AttemptQuality?,
            val feedbackDe: List<String>,
            val evaluation: SessionEvaluation,
        ) : SessionPhase
        data class Pause(val remainingS: Int) : SessionPhase
        data class Complete(val evaluation: SessionEvaluation, val outcomes: List<AttemptOutcome>) : SessionPhase
        data class Stopped(val messageDe: String, val outcomes: List<AttemptOutcome>) : SessionPhase
    }

    var phase: SessionPhase = SessionPhase.Preparation
        private set
    var sessionId: String? = null
        private set

    private var machine: GuidedAttemptMachine? = null
    private val outcomes = mutableListOf<AttemptOutcome>()
    // Recreated per pause so it always uses the current reference peak (a stale
    // low fallback threshold would let normal breathing falsely stop the session).
    private var pauseAbortGesture: StartGestureDetector? = null
    private var pauseStartNs = -1L
    private var pauseAnnounced = false

    fun confirmPreparation() {
        if (phase is SessionPhase.Preparation) startAttempt()
    }

    private fun startAttempt() {
        machine = GuidedAttemptMachine(policy, referencePeakHpa)
        phase = SessionPhase.InAttempt(outcomes.size, GuidedAttemptMachine.Phase.Ready(0.0), GuidedPromptsDe.READY)
    }

    fun onSample(s: SpiroSample): List<PromptEvent> = when (phase) {
        is SessionPhase.InAttempt -> {
            val m = machine ?: return emptyList()
            val events = m.onSample(s)
            when (m.phase) {
                GuidedAttemptMachine.Phase.Done, GuidedAttemptMachine.Phase.Aborted ->
                    phase = finishAttempt(m.result ?: m.snapshotResult())
                else -> phase = SessionPhase.InAttempt(outcomes.size, m.phase, m.instructionDe)
            }
            events
        }
        is SessionPhase.Pause -> stepPause(s)
        else -> emptyList()
    }

    private fun finishAttempt(r: AttemptResult): SessionPhase {
        val sid = sessionId ?: store.startSession(nowEpochMs()).id.also { sessionId = it }
        val index = outcomes.size
        store.appendAttempt(
            sid, r.samples,
            AttemptMeta(
                index = index,
                startedAtEpochMs = nowEpochMs(),
                sensorSource = sensorSource,
                deviceModel = deviceModel,
                appVersion = appVersion,
                analysisVersion = SPIRO_ANALYSIS_VERSION,
                calibrationLPerHpa = DEFAULT_K_L_PER_HPA,
                baselinePressureHpa = r.zeroBaselineHpa,
                guided = true,
                exhaleStartNs = r.exhaleStartNs,
                exhaleEndNs = r.exhaleEndNs,
            ),
        )
        // No detected exhale window (P5 timeout, external abort) -> the manoeuvre never
        // happened; do NOT analyze unbounded, or the start-gesture blow masquerades as a
        // tiny manoeuvre and phantom metrics reach the SessionEvaluator.
        val analyzed = if (r.exhaleStartNs == null || r.exhaleEndNs == null) null else runCatching {
            val series = SignalProcessing.toSeries(r.samples, r.zeroBaselineHpa)
            val t0 = r.samples.first().timestampNs
            val window = ((r.exhaleStartNs - t0) / 1e9 - GuidedTuning.EXHALE_WINDOW_LEAD_S)
                .coerceAtLeast(0.0)..((r.exhaleEndNs - t0) / 1e9)
            ManoeuvreAnalyzer.analyze(series, window)?.let { m ->
                m to QualityChecker.check(series, m, sessionBestPef())
            }
        }.getOrNull()
        outcomes += AttemptOutcome(index, analyzed?.first, analyzed?.second)
        if (analyzed?.second?.acceptable == true && r.peakOverpressureHpa > (referencePeakHpa ?: 0.0)) {
            referencePeakHpa = r.peakOverpressureHpa
            onReferencePeak(r.peakOverpressureHpa)
        }
        val eval = evaluate()
        sessionId?.let { id ->
            store.session(id)?.let { store.updateSession(it.copy(bestAttemptIndex = eval.bestAttemptIndex)) }
        }
        return SessionPhase.Feedback(
            attemptIndex = index,
            metrics = analyzed?.first,
            quality = analyzed?.second,
            feedbackDe = analyzed?.second?.issues?.map { feedbackDe(it) }
                ?.ifEmpty { emptyList() }
                ?: listOf(GuidedPromptsDe.UNANALYZABLE),
            evaluation = eval,
        )
    }

    private fun sessionBestPef(): Double? =
        outcomes.mapNotNull { it.metrics?.pefLs }.maxOrNull()

    private fun evaluate(): SessionEvaluation {
        val analyzable = outcomes.mapNotNull { o ->
            val m = o.metrics ?: return@mapNotNull null
            val q = o.quality ?: return@mapNotNull null
            m to q
        }
        // Note: SessionEvaluator's attemptLimitReached sees only analyzable attempts;
        // the conductor enforces the §5 cap on TOTAL attempts itself (Task 10).
        return SessionEvaluator.evaluate(analyzable)
    }

    // Implemented in Task 10:
    fun confirmFeedback() {}
    fun abortAttempt() {}
    private fun stepPause(s: SpiroSample): List<PromptEvent> = emptyList()
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedSessionConductorTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided session conductor — attempt lifecycle with persistence and analysis

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 10: GuidedSessionConductor — session rules

**Files:**
- Modify: `GuidedSessionConductor.kt` (fill `confirmFeedback`, `abortAttempt`, `stepPause`)
- Test: extend `GuidedSessionConductorTest.kt`

**Interfaces:** completes the conductor for the screen (Task 14).

- [ ] **Step 1: Write the failing tests**

```kotlin
    private fun endOfTrace(trace: List<SpiroSample>) = trace.last().timestampNs / 1e9

    private fun runAttempt(c: GuidedSessionConductor, t0S: Double): Double {
        val trace = happyAttemptTrace(t0S)
        feed(c, trace)
        return endOfTrace(trace)
    }

    @Test
    fun threeReproducibleAttemptsCompleteTheSession() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        var t = runAttempt(c, 0.0)
        repeat(2) {
            c.confirmFeedback()
            assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
            // 31 s of quiet advances the pause and rolls into the next attempt.
            val pauseTrace = GuidedTraceBuilder(t0S = t + 0.1).quiet(31.0).build()
            feed(c, pauseTrace)
            assertIs<GuidedSessionConductor.SessionPhase.InAttempt>(c.phase)
            t = runAttempt(c, endOfTrace(pauseTrace) + 0.1)
        }
        c.confirmFeedback()
        val done = assertIs<GuidedSessionConductor.SessionPhase.Complete>(c.phase)
        assertTrue(done.evaluation.complete)
        assertEquals(3, done.outcomes.size)
        // bestAttemptIndex persisted on the session
        val sid = assertNotNull(c.sessionId)
        assertTrue("bestAttemptIndex" in assertNotNull(io.files["$sid/session.json"]))
    }

    @Test
    fun eightAttemptsHardStopWithNotice() {
        val c = conductor()
        c.confirmPreparation()
        var t = 0.0
        repeat(8) {
            // Aborted/unanalyzable attempts (timeout in P5) still count toward the cap.
            val trace = GuidedTraceBuilder(t0S = t)
                .quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
                .tidal(3, 30.0).quiet(0.3).inhale(60.0).quiet(9.0).build()
            feed(c, trace)
            t = endOfTrace(trace) + 0.1
            if (it < 7) {
                c.confirmFeedback()
                val pause = GuidedTraceBuilder(t0S = t).quiet(31.0).build()
                feed(c, pause)
                t = endOfTrace(pause) + 0.1
            }
        }
        c.confirmFeedback()
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_LIMIT, stopped.messageDe)
        assertEquals(8, stopped.outcomes.size)
    }

    @Test
    fun pauseAnnouncesOnceAndCountsDown() {
        val c = conductor()
        c.confirmPreparation()
        val t = runAttempt(c, 0.0)
        c.confirmFeedback()
        val events = feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(5.0).build())
        assertEquals(1, events.count { it == PromptEvent.Say(GuidedPromptsDe.PAUSE) })
        val pause = assertIs<GuidedSessionConductor.SessionPhase.Pause>(c.phase)
        assertTrue(pause.remainingS in 24..26, "expected ~25 s left, got ${pause.remainingS}")
    }

    @Test
    fun abortGestureDuringPauseStopsSession() {
        val c = conductor()
        c.confirmPreparation()
        val t = runAttempt(c, 0.0)
        c.confirmFeedback()
        feed(c, GuidedTraceBuilder(t0S = t + 0.1).quiet(2.0).overpressure(2.5, 150.0).build())
        val stopped = assertIs<GuidedSessionConductor.SessionPhase.Stopped>(c.phase)
        assertEquals(GuidedPromptsDe.STOP_USER, stopped.messageDe)
    }

    @Test
    fun externalAbortPersistsPartialAttemptAsRejected() {
        val io = FakeSpiroFileIo()
        val c = conductor(io)
        c.confirmPreparation()
        // Interrupt mid-tidal: partial data only.
        feed(c, GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0).tidal(1, 30.0).build())
        c.abortAttempt()
        val fb = assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        assertEquals(listOf(GuidedPromptsDe.UNANALYZABLE), fb.feedbackDe)
        val sid = assertNotNull(c.sessionId)
        assertTrue(io.files.containsKey("$sid/attempt-0.csv"), "partial attempt must be persisted")
    }
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :shared:testDebugUnitTest --tests com.bluewinglabs.sensorapp.spirometry.guided.GuidedSessionConductorTest`
Expected: new tests FAIL (stubs do nothing).

- [ ] **Step 3: Implement** — replace the three stubs:

```kotlin
    fun confirmFeedback() {
        if (phase !is SessionPhase.Feedback) return
        val eval = evaluate()
        phase = when {
            eval.complete -> SessionPhase.Complete(eval, outcomes.toList())
            outcomes.size >= SessionEvaluator.MAX_ATTEMPTS ->
                SessionPhase.Stopped(GuidedPromptsDe.STOP_LIMIT, outcomes.toList())
            else -> {
                pauseStartNs = -1L
                pauseAnnounced = false
                pauseAbortGesture = StartGestureDetector(
                    GuidedTuning.GESTURE_FRACTION *
                        (referencePeakHpa ?: GuidedTuning.REF_PEAK_FALLBACK_HPA),
                )
                SessionPhase.Pause(SessionEvaluator.MIN_PAUSE_S)
            }
        }
    }

    /** External interruption (call, onStop): persist what we have, land in Feedback. */
    fun abortAttempt() {
        val m = machine ?: return
        if (phase !is SessionPhase.InAttempt) return
        phase = finishAttempt(m.result ?: m.snapshotResult())
        machine = null
    }

    private fun stepPause(s: SpiroSample): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        if (pauseStartNs < 0) pauseStartNs = s.timestampNs
        if (!pauseAnnounced) {
            pauseAnnounced = true
            events += PromptEvent.Say(GuidedPromptsDe.PAUSE)
        }
        if (pauseAbortGesture?.onSample(s.timestampNs, s.pressureHpa) == true) {
            phase = SessionPhase.Stopped(GuidedPromptsDe.STOP_USER, outcomes.toList())
            return events
        }
        val remaining = SessionEvaluator.MIN_PAUSE_S - ((s.timestampNs - pauseStartNs) / 1e9).toInt()
        if (remaining <= 0) startAttempt() else phase = SessionPhase.Pause(remaining)
        return events
    }
```

- [ ] **Step 4: Run the guided test suite**

Run: `./gradlew :shared:testDebugUnitTest --tests "com.bluewinglabs.sensorapp.spirometry.guided.*"`
Expected: PASS (all guided tests, Tasks 1–10).

- [ ] **Step 5: Commit**

```bash
git add shared/src
git commit -m "feat(spiro): guided session conductor — pauses, attempt cap, completion, aborts

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 11: Android settings — prompt policy + reference peak

**Files:**
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/settings/AndroidAppSettings.kt`

**Interfaces:**
- Produces (consumed by Tasks 12/14): `promptPolicy: StateFlow<PromptPolicy>`, `setPromptPolicy(PromptPolicy)`, `spiroReferencePeakHpa: StateFlow<Double?>`, `setSpiroReferencePeakHpa(Double)`.

- [ ] **Step 1: Implement** (SharedPreferences + StateFlow, mirroring `forceMockSensor`; no unit test — Context-bound one-liner accessors, covered by compilation and the Task 15 manual pass)

```kotlin
    private val _promptPolicy = MutableStateFlow(
        runCatching { PromptPolicy.valueOf(prefs.getString(KEY_PROMPT_POLICY, null) ?: "") }
            .getOrDefault(PromptPolicy.ContinuousCoaching),
    )
    val promptPolicy: StateFlow<PromptPolicy> = _promptPolicy.asStateFlow()

    fun setPromptPolicy(value: PromptPolicy) {
        prefs.edit().putString(KEY_PROMPT_POLICY, value.name).apply()
        _promptPolicy.value = value
    }

    private val _spiroReferencePeakHpa = MutableStateFlow(
        prefs.getFloat(KEY_SPIRO_REF_PEAK, -1f).takeIf { it > 0f }?.toDouble(),
    )
    val spiroReferencePeakHpa: StateFlow<Double?> = _spiroReferencePeakHpa.asStateFlow()

    fun setSpiroReferencePeakHpa(value: Double) {
        prefs.edit().putFloat(KEY_SPIRO_REF_PEAK, value.toFloat()).apply()
        _spiroReferencePeakHpa.value = value
    }
```

Add to the companion: `const val KEY_PROMPT_POLICY = "spiro_prompt_policy"`, `const val KEY_SPIRO_REF_PEAK = "spiro_reference_peak_hpa"`. Import `com.bluewinglabs.sensorapp.spirometry.guided.PromptPolicy`. Default is `ContinuousCoaching` (spec §3 prefers audible encouragement over the full blow) until E2 says otherwise.

- [ ] **Step 2: Build**

Run: `./gradlew :androidApp:assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add androidApp/src
git commit -m "feat(spiro): persist prompt policy and reference peak in app settings

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 12: PromptPlayer (TTS, tones, haptics)

**Files:**
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/PromptPlayer.kt`

**Interfaces:**
- Consumes: `PromptEvent`/`ToneKind`/`HapticKind` (Task 1).
- Produces (Task 14): `class PromptPlayer(context: Context) { fun play(events: List<PromptEvent>); fun release() }`. Degrades to tones+screen text when TTS init fails (design §2) — `play` never throws.

- [ ] **Step 1: Implement**

```kotlin
package com.bluewinglabs.sensorapp.ui.spirometry

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import com.bluewinglabs.sensorapp.spirometry.guided.HapticKind
import com.bluewinglabs.sensorapp.spirometry.guided.PromptEvent
import com.bluewinglabs.sensorapp.spirometry.guided.ToneKind
import java.util.Locale

/** Renders machine prompt events. Native German TTS per spec §4; never blocks the flow. */
class PromptPlayer(context: Context) {
    private var ttsReady = false
    private val tts = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) ttsReady = true
    }.also { it.language = Locale.GERMAN }
    private val tone = ToneGenerator(AudioManager.STREAM_MUSIC, VOLUME)
    private val vibrator = context.getSystemService(Vibrator::class.java)

    fun play(events: List<PromptEvent>) {
        events.forEach { e ->
            runCatching {
                when (e) {
                    is PromptEvent.Say ->
                        if (ttsReady) tts.speak(e.textDe, TextToSpeech.QUEUE_FLUSH, null, e.textDe.hashCode().toString())
                        else tone.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
                    is PromptEvent.Tone -> when (e.kind) {
                        ToneKind.Countdown, ToneKind.Confirm, ToneKind.Encourage ->
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP, SHORT_MS)
                        ToneKind.Start ->
                            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, LONG_MS)
                    }
                    is PromptEvent.Haptic -> when (e.kind) {
                        HapticKind.Confirm ->
                            vibrator?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
                    }
                }
            }
        }
    }

    fun release() {
        runCatching { tts.shutdown() }
        runCatching { tone.release() }
    }

    private companion object {
        const val VOLUME = 90
        const val SHORT_MS = 150
        const val LONG_MS = 450
    }
}
```

- [ ] **Step 2: Build**

Run: `./gradlew :androidApp:assembleDebug`
Expected: BUILD SUCCESSFUL. (Audio hardware behavior is verified in the Task 15 manual pass; the shared tests already pin *which* events fire.)

- [ ] **Step 3: Commit**

```bash
git add androidApp/src
git commit -m "feat(spiro): prompt player rendering guided events via TTS, tones and haptics

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 13: Foreground service + manifest

**Files:**
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/spirometry/SpiroSessionService.kt`
- Modify: `androidApp/src/androidMain/AndroidManifest.xml`

**Interfaces:**
- Produces (Task 14): `SpiroSessionService.start(context)` / `SpiroSessionService.stop(context)`.

- [ ] **Step 1: Implement the service**

```kotlin
package com.bluewinglabs.sensorapp.spirometry

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Keeps the process foreground during a guided session so Android doesn't kill
 * sensor capture mid-manoeuvre (spec §4 "Messung als Foreground Service").
 */
class SpiroSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Spirometrie-Messung", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Spirometrie-Messung läuft")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "spiro_session"
        private const val NOTIFICATION_ID = 431

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SpiroSessionService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SpiroSessionService::class.java))
        }
    }
}
```

- [ ] **Step 2: Manifest** — add above `<application>`:

```xml
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
```

and inside `<application>`:

```xml
        <service
            android:name=".spirometry.SpiroSessionService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Active spirometry measurement session keeping barometer capture alive" />
        </service>
```

(`specialUse` deliberately — the `health` type drags in body-sensor permissions the barometer doesn't need; design §4.)

- [ ] **Step 3: Build**

Run: `./gradlew :androidApp:assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add androidApp/src
git commit -m "feat(spiro): foreground service keeping guided sessions alive

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 14: GuidedMeasurementScreen + navigation + robustness

**Files:**
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/GuidedMeasurementScreen.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/navigation/NavGraph.kt` (new route `spiroGuided`)
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/settings/SettingsScreen.kt` (developer entry + policy switch)

**Interfaces:**
- Consumes: conductor (Tasks 9–10), `PromptPlayer` (12), `SpiroSessionService` (13), settings (11), `SensorSourceProvider.createForMeasurement`, `SpiroSample`.

- [ ] **Step 1: Implement the screen**

```kotlin
package com.bluewinglabs.sensorapp.ui.spirometry

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.bluewinglabs.sensorapp.BuildConfig
import com.bluewinglabs.sensorapp.sensor.SensorSourceProvider
import com.bluewinglabs.sensorapp.settings.AndroidAppSettings
import com.bluewinglabs.sensorapp.spirometry.SpiroSessionService
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.guided.*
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

    val conductor = remember {
        GuidedSessionConductor(
            store = store,
            policy = settings.promptPolicy.value,
            nowEpochMs = { System.currentTimeMillis() },
            sensorSource = if (forceMock || !provider.barometerAvailable) "mock" else "barometer",
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = BuildConfig.VERSION_NAME ?: "dev",
            referencePeakHpa = settings.spiroReferencePeakHpa.value,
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
        SpiroSessionService.start(context)
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity?.let {
            WindowCompat.getInsetsController(it.window, it.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        runCatching { activity?.startLockTask() }  // §4 screen pinning; user may decline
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
            SpiroSessionService.stop(context)
            player.release()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) conductor.abortAttempt()  // Review Focus 5
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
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
                    is GuidedAttemptMachine.Phase.Tidal ->
                        Text("Atemzug ${mp.cycles + 1} von ${GuidedTuning.TIDAL_CYCLES}")
                    is GuidedAttemptMachine.Phase.ForcedExhale -> {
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
                    is GuidedAttemptMachine.Phase.Recovery ->
                        Text("Noch ${mp.remainingS.toInt() + 1} s")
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
                Spacer(Modifier.height(24.dp))
                Button(onClick = {
                    conductor.confirmFeedback()
                    phase = conductor.phase
                }) { Text("Weiter") }
            }
            is GuidedSessionConductor.SessionPhase.Pause ->
                Text("Pause — nächster Versuch in ${p.remainingS} s", style = MaterialTheme.typography.titleLarge)
            is GuidedSessionConductor.SessionPhase.Complete -> {
                Text("Sitzung abgeschlossen", style = MaterialTheme.typography.titleLarge)
                Text("${p.evaluation.acceptableCount} akzeptable Versuche" +
                    (p.evaluation.bestAttemptIndex?.let { ", bester: Versuch ${it + 1}" } ?: ""))
                Spacer(Modifier.height(24.dp))
                Button(onClick = onBack) { Text("Fertig") }
            }
            is GuidedSessionConductor.SessionPhase.Stopped -> {
                Text(p.messageDe, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(24.dp))
                Button(onClick = onBack) { Text("Fertig") }
            }
        }
    }
}

private fun fmt2(v: Double) = ((v * 100).toLong() / 100.0).toString()
```

- [ ] **Step 2: Wire navigation** — in `NavGraph.kt` add after the `spiroLab` composable:

```kotlin
        composable("spiroGuided") {
            GuidedMeasurementScreen(onBack = { navController.popBackStack() })
        }
```

and pass the callback through `SettingsScreen(... onOpenSpiroGuided = { navController.navigate("spiroGuided") })`.

- [ ] **Step 3: Settings entry** — in `SettingsScreen.kt`: add parameter `onOpenSpiroGuided: () -> Unit = {}` to the signature, then duplicate the existing "Spirometry lab" clickable row (SettingsScreen.kt:121-126) directly below it with `Text("Geführte Messung")` and `clickable(onClick = onOpenSpiroGuided)`. Below that, add a policy switch row inside the Developer section:

```kotlin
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
```

(`settings` is already injected in `SettingsScreen`; add the `PromptPolicy` import.)

- [ ] **Step 4: Build + install**

Run: `./gradlew :androidApp:installDebug`
Expected: BUILD SUCCESSFUL; on the emulator with "force simulated sensor" enabled, Settings → Developer → Geführte Messung shows the preparation card. The mock sine source won't complete a session (no forced exhale) — full manual pass is Task 15 with the box.

- [ ] **Step 5: Commit**

```bash
git add androidApp/src
git commit -m "feat(spiro): guided measurement screen with §4 session plumbing

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```

---

### Task 15: Full verification + docs

**Files:**
- Modify: `CLAUDE.md` (spirometry section), `docs/SPIRO_BOX_EXPERIMENTS.md` (E2 pointer)

- [ ] **Step 1: Full multiplatform test + build sweep**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :shared:linkDebugFrameworkIosSimulatorArm64`
Expected: PASS — commonTest guided suite runs on all targets (pure Kotlin, no expect/actual added; desktop target unaffected).

- [ ] **Step 2: Emulator smoke pass** (mock sensor): navigate to Geführte Messung, confirm preparation card → P1 bar appears, back navigation restores system bars and stops the service (check `adb shell dumpsys activity services | grep Spiro` is empty after leaving).

- [ ] **Step 3: Update docs**

In `CLAUDE.md`, extend the Spirometry paragraph with one sentence:

> Phase 2 adds the guided session flow: `shared/.../spirometry/guided/` (sample-driven `GuidedAttemptMachine` + `GuidedSessionConductor`, prompt events as data, `PromptPolicy` switch pending E2) with the Android shell in `ui/spirometry/GuidedMeasurementScreen.kt` (TTS `PromptPlayer`, `SpiroSessionService`, keep-screen-on/immersive/pinning). Entry: Settings → Developer → Geführte Messung.

In `docs/SPIRO_BOX_EXPERIMENTS.md` E2 section, append: "The `PromptPolicy` default lives in `AndroidAppSettings` (`ContinuousCoaching`); flip it there when this experiment decides."

- [ ] **Step 4: Commit**

```bash
git add CLAUDE.md docs
git commit -m "docs(spiro): Phase 2 guided flow — CLAUDE.md and experiment protocol pointers

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>"
```
