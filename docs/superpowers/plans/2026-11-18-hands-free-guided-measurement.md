# Hands-free Guided Measurement Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A guided spirometry session runs end to end in a closed box without touching the phone, measures the box leak per session, corrects the flow-volume analysis for it, and leaves browsable, exportable results.

**Architecture:** All logic stays sample-driven in `:shared` commonMain: a new `BoxCheckMachine` runs once per session before the first attempt, `LeakModel` fits the leak time constant τ, and `SignalProcessing.toSeries` applies the correction before differentiation. `GuidedSessionConductor` gains the box-check phase, spoken feedback and timed auto-advance. The Android shell gets the box-check UI, a session list/detail with export, and a developer setting for the litre factor.

**Tech Stack:** Kotlin 2.1.20 Multiplatform, Compose Multiplatform 1.7.3, kotlinx-serialization, kotlin.test, Koin (Android only), Android FileProvider + `java.util.zip`.

**Spec:** `docs/superpowers/specs/2026-11-18-hands-free-guided-measurement-design.md`

## Global Constraints

- No tap may be needed between the start tap and the closing announcement.
- Health data stays on the device; export only via the system share sheet, started by the user (DSGVO Art. 9).
- Never force a loop closed: no correction when the box check failed, τ < `GuidedTuning.LEAK_MIN_TAU_S` or fit R² < `GuidedTuning.LEAK_MIN_R2`.
- Leak-correction reference is the **zeroing baseline** (ambient), integrated over the whole attempt, applied before the v5 rebase.
- `SPIRO_ANALYSIS_VERSION` goes from 5 to 6. Sessions without a box check analyse exactly as v5.
- Calibration rule: `calibrationId == null` ⇒ uncalibrated ⇒ use the developer factor if set; an attempt with its own `calibrationId` keeps its own factor.
- Shared code uses `kotlin.math` only (no JVM APIs). User-facing strings German in `GuidedPromptsDe`; code, comments, commits English.
- Green before every commit: `./gradlew :shared:allTests`; at the end additionally `./gradlew ktlintCheck :androidApp:assembleDebug`. Do not regenerate ktlint baselines; fix violations in touched code.

## Review Focus

1. The person breathes in or lets air back during the leak hold → poor fit → **no** correction, session continues (test in Task 1 and Task 3).
2. Nobody blows during the box check (not ready yet) → box check times out, is announced, first attempt starts, analysis runs uncorrected (Task 3, Task 4).
3. Sessions recorded before this change (no `boxCheck`, `calibrationId == null`) render exactly the v5 curve and metrics when no developer factor is set (Task 5).
4. The app goes to background (`ON_STOP`) during the box check → no crash, nothing half-written, `abortAttempt` is a no-op there (Task 4).
5. The closing announcement is emitted exactly once, and Complete/Stopped release screen pinning so "Fertig" and navigation work (Task 4 test, Task 6 manual check).

---

### Task 1: Leak model and corrected series

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/LeakModel.kt`
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SignalProcessing.kt` (`toSeries`, version constant)
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedModels.kt` (`GuidedTuning` constants)
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/LeakModelTest.kt`

**Interfaces:**
- Produces: `data class LeakFit(val tauS: Double, val r2: Double)`;
  `object LeakModel { fun fitTau(samples: List<SpiroSample>, baselineHpa: Double): LeakFit?; fun usable(fit: LeakFit?): Boolean }`;
  `SignalProcessing.toSeries(samples, baselineHpa, kLPerHpa = DEFAULT_K_L_PER_HPA, smoothWindow = 5, leakTauS: Double? = null)`.
- Produces constants in `GuidedTuning`: `LEAK_MIN_TAU_S = 3.0`, `LEAK_MIN_R2 = 0.9`, `LEAK_SETTLE_S = 0.3`, `LEAK_HOLD_S = 3.0`.

- [ ] **Step 1: Write failing tests** in `LeakModelTest`:
  - `fitRecoversTauFromExponentialDecay`: samples at 40 Hz, `p = 1000 + 8·e^(−t/6)` for 3 s → `fitTau(...,1000.0)!!.tauS` within ±5 % of 6.0, `r2 > 0.99`.
  - `fitRejectsReInhale`: same decay but pressure drops below baseline after 1 s → `usable(fit) == false`.
  - `fitReturnsNullBelowNoiseFloor`: overpressure < 0.05 hPa throughout → `null`.
  - `usableRequiresMinTauAndR2`: `usable(LeakFit(2.0, 0.99)) == false`, `usable(LeakFit(6.0, 0.5)) == false`, `usable(LeakFit(6.0, 0.95)) == true`, `usable(null) == false`.
  - `toSeriesWithoutTauIsUnchanged`: `toSeries(x, b)` and `toSeries(x, b, leakTauS = null)` have identical `volumeL`.
  - `toSeriesCorrectsLeakingPlateau`: trace = quiet 1 s, step to +10 hPa then decaying with τ = 6 s for 4 s; with `leakTauS = 6.0` the last corrected volume is within 2 % of `10 · k`; uncorrected is < 60 % of it.
- [ ] **Step 2: Run** `./gradlew :shared:desktopTest --tests '*LeakModelTest*'` → FAIL (unresolved `LeakModel`).
- [ ] **Step 3: Implement.** `fitTau`: least-squares line through `ln(p − baseline)` vs. time over samples with overpressure > 0.05 hPa, starting `LEAK_SETTLE_S` after the maximum; τ = −1/slope; R² of that line; null for < 10 usable points or slope ≥ 0. In `toSeries`, when `leakTauS != null`, replace `v` by `v[i] + Σ trapezoid(v/τ)` from index 0 before computing flow (constant offsets cancel at the v5 rebase). Bump `SPIRO_ANALYSIS_VERSION` to 6 with a comment line `// v6: optional per-session leak correction (box check)`.
- [ ] **Step 4: Run** the test class → PASS; then `./gradlew :shared:allTests` → PASS (existing v5 tests unchanged because the default is null).
- [ ] **Step 5: Commit** `feat(spiro): leak time-constant fit and leak-corrected series (analysis v6)`.

### Task 2: Store box-check data with the session

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStore.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStoreTest.kt`, `.../store/AttemptMetaCompatTest.kt`

**Interfaces:**
- Produces: `@Serializable enum class BoxCheckStatus { Ok, Leaky, PoorFit, NoBlow }`;
  `@Serializable data class BoxCheckMeta(val status: BoxCheckStatus, val baselineHpa: Double, val tauS: Double? = null, val r2: Double? = null)`;
  `SessionMeta.boxCheck: BoxCheckMeta? = null`, `SessionMeta.acceptedCount: Int = 0`;
  `SpirometrySessionStore.saveBoxCheck(sessionId: String, samples: List<SpiroSample>, meta: BoxCheckMeta)` (writes `$sessionId/boxcheck.csv` and sets `SessionMeta.boxCheck`);
  `SpirometrySessionStore.boxCheckSamples(sessionId: String): List<SpiroSample>`;
  `SpirometrySessionStore.sessionDirPath(sessionId: String): String` (absolute path, for export);
  `fun BoxCheckMeta.correctionTauS(): Double?` = `tauS` when `status == Ok` and `LeakModel.usable(LeakFit(tauS, r2))`, else null.

- [ ] **Step 1: Failing tests:** `saveBoxCheckRoundTrips` (meta and samples read back equal); `legacySessionJsonWithoutBoxCheckDecodes` (`{"id":"session-1","startedAtEpochMs":1}` → `boxCheck == null`); `correctionTauOnlyForOkStatus` (`Leaky` with τ 6/R² 0.99 → null; `Ok` with τ 6/R² 0.99 → 6.0).
- [ ] **Step 2: Run** the store tests → FAIL.
- [ ] **Step 3: Implement** the types and methods above (reuse `SpiroCsv`).
- [ ] **Step 4: Run** `./gradlew :shared:allTests` → PASS.
- [ ] **Step 5: Commit** `feat(spiro): persist per-session box check`.

### Task 3: Box-check machine

**Files:**
- Create: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/BoxCheckMachine.kt`
- Modify: `.../guided/GuidedModels.kt` (prompts, `BOX_CHECK_BLOW_TIMEOUT_S = 15.0`)
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/BoxCheckMachineTest.kt`

**Interfaces:**
- Consumes: `StartGestureDetector`, `LeakModel` (Task 1), `BoxCheckStatus`/`BoxCheckMeta` (Task 2).
- Produces:
  ```kotlin
  class BoxCheckMachine(referencePeakHpa: Double?) {
      sealed interface Phase {
          data class Zeroing(val progress: Double) : Phase
          data class Blow(val progress: Double) : Phase
          data class Hold(val progress: Double) : Phase
          data object Done : Phase
      }
      val phase: Phase
      val instructionDe: String
      val result: BoxCheckResult?          // non-null once Done
      fun onSample(s: SpiroSample): List<PromptEvent>
  }
  data class BoxCheckResult(val samples: List<SpiroSample>, val meta: BoxCheckMeta)
  ```
- Prompts (exact copy, in `GuidedPromptsDe`):
  `BOX_CHECK_BLOW = "Box-Check: gleichmäßig in das Mundstück pusten, bis der Balken voll ist."`,
  `BOX_CHECK_HOLD = "Jetzt aufhören zu pusten — Luft anhalten und die Lippen am Mundstück lassen."`,
  `BOX_CHECK_OK = "Die Box ist dicht genug."`,
  `BOX_CHECK_LEAKY = "Die Box verliert schnell Luft. Deckel und Mundstück prüfen. Die Messung läuft trotzdem weiter."`,
  `BOX_CHECK_FAILED = "Box-Check nicht gelungen — die Messung läuft ohne Leck-Korrektur weiter."`.
  Zeroing reuses `GuidedPromptsDe.ZEROING`.

Flow: Zeroing (`GuidedTuning.ZEROING_S`, baseline = mean, grace `INSTRUCTION_GRACE_S`) → Blow (start gesture with `GESTURE_FRACTION · (referencePeakHpa ?: REF_PEAK_FALLBACK_HPA)`, emits `Tone(Confirm)` + `Haptic(Confirm)` + `Say(BOX_CHECK_HOLD)` when full; timeout `BOX_CHECK_BLOW_TIMEOUT_S` → Done/NoBlow + `Say(BOX_CHECK_FAILED)`) → Hold (`LEAK_HOLD_S + LEAK_SETTLE_S`, then fit on the hold samples) → Done with status `Ok` (usable fit) / `Leaky` (fit with τ < `LEAK_MIN_TAU_S`, R² ok) / `PoorFit` (otherwise) and the matching Say.

- [ ] **Step 1: Failing tests** (traces via `GuidedTraceBuilder`; add `decay(durationS: Double, startHpa: Double, tauS: Double)` and `boxCheck(tauS: Double = 8.0)` = quiet 3 s + overpressure 2.5 s at 3 hPa + decay 4 s, used again in Task 4):
  - `tightBoxGivesOkWithTau`: quiet 3 s, overpressure 2.5 s at 3 hPa, decay 4 s τ = 8 → `Done`, status `Ok`, τ within ±10 % of 8.
  - `leakyBoxIsFlagged`: same with τ = 1.5 → status `Leaky`, last event `Say(BOX_CHECK_LEAKY)`.
  - `reInhaleDuringHoldIsPoorFit` (Review Focus 1): decay then drop to −2 hPa → `PoorFit`.
  - `noBlowTimesOut` (Review Focus 2): quiet 20 s → `Done`, status `NoBlow`, `Say(BOX_CHECK_FAILED)`.
  - `samplesAreKept`: `result!!.samples.size` equals the number of fed samples.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** `BoxCheckMachine` as above.
- [ ] **Step 4: Run** `./gradlew :shared:allTests` → PASS.
- [ ] **Step 5: Commit** `feat(spiro): hands-free box check (zero point + leak hold)`.

### Task 4: Conductor — box check, spoken feedback, auto-advance, closing

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedSessionConductor.kt`
- Modify: `.../guided/GuidedModels.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedSessionConductorTest.kt`

**Interfaces:**
- Consumes: `BoxCheckMachine` (Task 3), `saveBoxCheck`, `BoxCheckMeta.correctionTauS()` (Task 2), `toSeries(leakTauS)` (Task 1), `CalibrationSetting` (Task 5 defines it in `GuidedAnalysis.kt`; create it here if Task 5 is not done yet: `data class CalibrationSetting(val id: String, val kLPerHpa: Double)` in package `...spirometry.guided`).
- Produces:
  - Constructor param `calibration: CalibrationSetting? = null`; attempts store `calibrationId = calibration?.id`, `calibrationLPerHpa = calibration?.kLPerHpa ?: DEFAULT_K_L_PER_HPA`; live analysis uses the same k.
  - New phase `SessionPhase.BoxCheck(val phase: BoxCheckMachine.Phase, val instructionDe: String)`.
  - `SessionPhase.Feedback` gains `val autoAdvanceInS: Int`.
  - `confirmPreparation()` now creates the session (`store.startSession`) and enters `BoxCheck`; on box-check Done it calls `saveBoxCheck` and starts attempt 0. `finishAttempt` no longer creates the session lazily.
  - `val leakTauS: Double?` (from the box check, via `correctionTauS()`), used in `finishAttempt` for `toSeries(..., leakTauS = leakTauS)`.
  - `finishAttempt` writes `acceptedCount = outcomes.count { it.quality?.acceptable == true }` together with `bestAttemptIndex` into `SessionMeta`.
  - Feedback: `finishAttempt` emits `Say(GuidedPromptsDe.attemptResult(index, acceptable, firstReasonDe))` where
    `fun attemptResult(index: Int, acceptable: Boolean, reasonDe: String?): String` returns `"Versuch ${index + 1} akzeptabel."` or `"Versuch ${index + 1} verworfen: $reasonDe"` (`reasonDe` = first `feedbackDe` line, or `UNANALYZABLE`). `onSample` in Feedback counts sample time and calls `confirmFeedback()` after `GuidedTuning.FEEDBACK_ADVANCE_S = 8.0`.
  - On entering `Complete` or `Stopped` (any path) emit once `Say(GuidedPromptsDe.SESSION_DONE)` with `SESSION_DONE = "Messung beendet. Du kannst die Box jetzt öffnen."` (for `Stopped` say its `messageDe` first, then `SESSION_DONE`).
  - `onSample` must return events produced by `finishAttempt`/phase changes (currently it returns only machine events).

- [ ] **Step 1: Failing tests:**
  - `preparationStartsBoxCheckAndCreatesSession`: after `confirmPreparation()`, phase is `BoxCheck`, `store.sessions().size == 1`.
  - `boxCheckResultIsPersistedAndAttemptStarts`: feed a tight-box trace → `store.session(id)!!.boxCheck!!.status == Ok`, phase `InAttempt(0, Ready, …)`.
  - `noBlowBoxCheckStillStartsAttempt` (Review Focus 2): quiet 20 s → status `NoBlow`, `InAttempt`, `leakTauS == null`.
  - `feedbackIsSpokenAndAutoAdvances`: run one full attempt (existing builder helpers) → events contain a `Say` starting with `"Versuch 1 "`; feeding 8 s of quiet samples moves Feedback → Pause without `confirmFeedback()`.
  - `closingAnnouncementOnce` (Review Focus 5): drive to `Stopped` via the pause abort gesture → exactly one `Say(SESSION_DONE)` across all returned events, none on further samples.
  - `abortDuringBoxCheckIsNoOp` (Review Focus 4): `abortAttempt()` during `BoxCheck` leaves phase `BoxCheck`, no exception.
  - `calibrationSettingIsStored`: conductor with `CalibrationSetting("pump-1", 0.3)` → stored attempt meta has `calibrationId == "pump-1"`, `calibrationLPerHpa == 0.3`.
  - Update existing conductor tests: they now pass through the box check first (prepend a box-check trace via a helper `GuidedTraceBuilder.boxCheck()`; keep their assertions).
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** the changes above. Keep `confirmFeedback()` public (the screen may still offer a skip button).
- [ ] **Step 4: Run** `./gradlew :shared:allTests` → PASS.
- [ ] **Step 5: Commit** `feat(spiro): hands-free session — box check, spoken feedback, auto-advance`.

### Task 5: Stored analysis — leak correction and factor rule

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAnalysis.kt`
- Test: `shared/src/commonTest/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAnalysisTest.kt`

**Interfaces:**
- Produces: `data class CalibrationSetting(val id: String, val kLPerHpa: Double)` (move here if Task 4 created it elsewhere);
  `GuidedAnalysis.storedCurve(store, sessionId, index, calibration: CalibrationSetting? = null): StoredCurve?`;
  `StoredCurve(attemptIndex, curve, uncalibrated: Boolean, calibrationId: String?, leakCorrected: Boolean)`.
- Rule: `k = if (meta.calibrationId != null) meta.calibrationLPerHpa ?: DEFAULT_K else calibration?.kLPerHpa ?: meta.calibrationLPerHpa ?: DEFAULT_K`; `uncalibrated = meta.calibrationId == null && calibration == null`; `calibrationId = meta.calibrationId ?: calibration?.id`; `leakTauS = store.session(sessionId)?.boxCheck?.correctionTauS()`; `leakCorrected = leakTauS != null`.

- [ ] **Step 1: Failing tests:** `legacyAttemptMatchesV5` (Review Focus 3: no box check, no setting → curve metrics equal `FlowVolumeCurveBuilder.build(toSeries(...))` without τ, `uncalibrated == true`, `leakCorrected == false`); `developerFactorAppliesToUncalibrated` (setting k 0.2 → FVC is half of k 0.4 result, `uncalibrated == false`, `calibrationId == "x"`); `ownCalibrationWins` (meta id "a"/k 0.3, setting 0.2 → uses 0.3); `okBoxCheckCorrects` (session with `Ok` τ → `leakCorrected == true` and FVC larger than uncorrected); `leakyBoxCheckDoesNotCorrect`.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :shared:allTests` → PASS.
- [ ] **Step 5: Commit** `feat(spiro): stored curves use box-check leak correction and developer factor`.

### Task 6: Android — guided screen, factor setting

**Files:**
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/settings/AndroidAppSettings.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/settings/SettingsScreen.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/GuidedMeasurementScreen.kt`
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/SpiroResults.kt`

**Interfaces:**
- Produces: `AndroidAppSettings.spiroCalibration: StateFlow<CalibrationSetting?>`, `setSpiroCalibration(value: CalibrationSetting?)` (prefs keys `spiro_cal_id`, `spiro_cal_k`);
  `@Composable fun AttemptCurves(store, sessionId: String?, indices: List<Int>, bestIndex: Int?, calibration: CalibrationSetting?)` and `@Composable fun AttemptMetricsRow(curve: GuidedAnalysis.StoredCurve)` in `SpiroResults.kt` (moved out of the guided screen; shows "Leck-korrigiert" / "ohne Leck-Korrektur" and the calibration id or "unkalibriert").

- [ ] **Step 1:** Settings: in the Developer section add "Liter-Faktor (L/hPa)" with two text fields (id, factor), "Speichern" and "Entfernen". Invalid or ≤ 0 factor shows an error and saves nothing.
- [ ] **Step 2:** Guided screen: pass `settings.spiroCalibration.value` to the conductor; render `SessionPhase.BoxCheck` (instruction + progress bar per sub-phase, like Ready/Zeroing); in Feedback replace the "Weiter" button by "Weiter in N s" text plus a small `TextButton("Überspringen")` calling `confirmFeedback()`; on entering `Complete`/`Stopped` call `activity?.stopLockTask()` and show system bars.
- [ ] **Step 3:** Build `./gradlew :androidApp:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 4: Manual check with the simulated sensor** (Settings → Developer → force mock): start "Geführte Messung", confirm the box-check phase appears, feedback advances without a tap, the end screen is unpinned. Note in the commit body what was checked.
- [ ] **Step 5: Commit** `feat(android): hands-free guided screen, box-check UI, litre factor setting`.

### Task 7: Android — session list, detail, export

**Files:**
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/SpiroSessionListScreen.kt`
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/spirometry/SpiroSessionDetailScreen.kt`
- Create: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/spirometry/SessionExporter.kt`
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/navigation/NavGraph.kt` (routes `spiroSessions`, `spiroSession/{id}`)
- Modify: `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/ui/settings/SettingsScreen.kt` (entry "Messungen" under "Geführte Messung")
- Modify: `androidApp/src/androidMain/res/xml/file_paths.xml` (add `<cache-path name="spiro-export" path="spiro-export/" />`)

**Interfaces:**
- Consumes: `store.sessions()`, `store.session(id)`, `store.sessionDirPath(id)` (Task 2), `AttemptCurves`/`AttemptMetricsRow` (Task 6).
- Produces: `object SessionExporter { fun zip(context: Context, sessionDir: File, sessionId: String): File }` → `cacheDir/spiro-export/<sessionId>.zip` containing every file of the session folder; share via `FileProvider` + `Intent.ACTION_SEND` (`application/zip`), chooser title "Messung exportieren".
- List row: date/time (local), "${attemptCount} Versuche, ${acceptedCount} akzeptabel" from `SessionMeta`, box-check status text (`Ok` → "Box dicht", `Leaky` → "Box undicht", `PoorFit`/`NoBlow` → "ohne Leck-Korrektur", null → "kein Box-Check"). Older sessions show their stored `acceptedCount` default 0.
- Detail: `AttemptCurves` for all attempts, `AttemptMetricsRow` per attempt, box-check τ (s) and R², "Exportieren" button.

- [ ] **Step 1:** Implement `SessionExporter.zip` and a unit-free manual check: export one mock session, open the zip on the Mac, confirm `session.json`, `boxcheck.csv`, `attempt-*.csv`, `attempt-*.meta.json`.
- [ ] **Step 2:** Implement list and detail screens and navigation.
- [ ] **Step 3:** `./gradlew :androidApp:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 4: Commit** `feat(android): spirometry session history with diagrams and export`.

### Task 8: Device-test checklist and final verification

**Files:**
- Create: `docs/SPIRO_DEVICE_TEST.md`
- Modify: `CLAUDE.md` (Spirometry paragraph: one sentence on box check, leak correction v6, session list/export, developer litre factor)

- [ ] **Step 1:** Write the checklist: install (`./gradlew :androidApp:installDebug`, app id `com.bluewinglabs.sensorapp`, debug build needed for the Developer section), box setup, start tap, what the person hears and does in order (box check, attempts, closing), where results are (Settings → Developer → Messungen), how to export, and that values stay "unkalibriert" until a factor is entered.
- [ ] **Step 2:** Run `./gradlew ktlintCheck :shared:allTests :androidApp:assembleDebug` → all green.
- [ ] **Step 3: Commit** `docs(spiro): device test checklist for hands-free measurement`.
