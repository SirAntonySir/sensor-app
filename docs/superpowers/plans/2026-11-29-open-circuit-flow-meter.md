# Open-circuit flow-meter measurement Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the guided attempt as an open-circuit manoeuvre (breathe off the mouthpiece, seal at full inspiration, forced exhale, forced inhale, mouth off) on a flow-meter model of the vented box.

**Architecture:** Shared Kotlin (`shared/.../spirometry/`): a vent-flow estimator feeds the rewritten `GuidedAttemptMachine`; phases are gated by a speech-finished signal the Android `PromptPlayer` reports back. Analysis integrates pressure (`V = K·(∫p dt + τ·p)`), analysis version 7.

**Tech Stack:** Kotlin Multiplatform, kotlin.test, Jetpack Compose (Android), Android TextToSpeech.

**Spec:** `docs/superpowers/specs/2026-11-29-open-circuit-flow-meter-design.md`

## Global Constraints

- `kotlin.math` only in common code; no JVM-only APIs.
- All timing from `SpiroSample.timestampNs`, never wall clock (except the speech-finished signal, which arrives as an event).
- `SPIRO_ANALYSIS_VERSION = 7`; `DEFAULT_K_L_PER_HPA_S = 0.09`; `DEFAULT_BOX_TAU_S = 0.2`; `REF_PEAK_FALLBACK_HPA = 15.0`.
- Stored JSON stays backward compatible (`AttemptMetaCompatTest`, `ignoreUnknownKeys`); `BoxCheckStatus` keeps `Leaky` for old files.
- ktlint clean (`./gradlew ktlintCheck`); fix resurfaced baseline violations in touched code.
- UI/prompt copy German, code/comments/commits English. Health data stays local.

## Review Focus

1. Mouth taken off right after the forced inhale: the p jump to 0 must not open a new exhale (machine is in Recovery by then) — test `mouthOffSpikeAfterInhaleDoesNotRestartExhale`.
2. TTS never reports done (engine missing): the attempt must still arm via the text-length fallback — test `armsByFallbackWhenSpeechNeverFinishes`.
3. User blows while the prepare announcement still plays: ignored, no exhale marker — test `blowDuringAnnouncementIsIgnored`.
4. User stops blowing and never inhales: exhale ends after 1 s quiet, attempt kept without inhale limb — test `exhaleEndsOnFlowStopWithoutInhale`.
5. Box not quiet during prepare (person breathes into it): zero point falls back after the timeout instead of trapping — test `noisyPrepareFallsBackToAverageZero`.

---

### Task 1: Flow-meter analysis model and calibration unit

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/analysis/SignalProcessing.kt`
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/guided/GuidedAnalysis.kt`
- Modify: `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/spirometry/store/SpirometrySessionStore.kt`
- Modify: `androidApp/.../settings/AndroidAppSettings.kt`, `androidApp/.../ui/settings/SettingsScreen.kt`, `androidApp/.../ui/spirometry/SpirometryLabScreen.kt`, `SpiroResults.kt`
- Test: `shared/src/commonTest/.../analysis/SignalProcessingTest.kt`, `guided/GuidedAnalysisTest.kt`, `store/AttemptMetaCompatTest.kt`

**Interfaces:**
- Produces: `SignalProcessing.toSeries(samples, baselineHpa, kLPerHpaS: Double = DEFAULT_K_L_PER_HPA_S, smoothWindow: Int = 5, boxTauS: Double = DEFAULT_BOX_TAU_S): FlowVolumeSeries`; `CalibrationSetting(id: String, kLPerHpaS: Double)`; `AttemptMeta.calibrationLPerHpaS: Double?`, `AttemptMeta.boxTauS: Double?` (legacy `calibrationLPerHpa` kept, ignored by v7); `BoxCheckMeta.boxTauS(): Double` (fit τ when status Ok, else default); `GuidedAnalysis.StoredCurve.boxTauS: Double` replaces `leakCorrected`.

- [ ] Tests: constant 10 hPa for 2 s with K 0.1, τ 0.2 → final volume ≈ 2.0 L (±2 %) and flow ≈ 1.0 L/s mid-plateau; `volumeL[0] == 0.0`; old meta JSON with only `calibrationLPerHpa` decodes and `storedCurve` reports uncalibrated.
- [ ] Implement `V_i = K·(Σtrapezoid (p−p0)dt + τ·(p_i − p_0))`; bump version comment (v7: flow-meter model).
- [ ] Settings: new pref key `spiro_cal_k_flow` (old `spiro_cal_k` ignored), label "Faktor (L/(hPa·s))".
- [ ] Run `./gradlew :shared:testDebugUnitTest` → PASS; commit.

### Task 2: Box check measures the vent

**Files:** `guided/BoxCheckMachine.kt`, `analysis/LeakModel.kt`, `guided/GuidedModels.kt`, `store/SpirometrySessionStore.kt` (enum `Blocked`); tests `LeakModelTest.kt`, `BoxCheckMachineTest.kt`

**Interfaces:**
- Produces: `LeakModel.fitVentTau(samples, baselineHpa): LeakFit?` — fits only the fast decay (samples from the peak until over < 15 % of peak, max 1 s); `BoxCheckStatus.Blocked`; verdict Ok when τ ∈ [`VENT_TAU_MIN_S` 0.03, `VENT_TAU_MAX_S` 1.0], Blocked when τ > 1.0, PoorFit otherwise. Hold ends `VENT_HOLD_S` = 1.5 s after the peak.

- [ ] Tests: synthetic decay τ 0.2 s followed by a 2 s slow tail (τ 1.5 s at 25 % amplitude) fits τ within ±30 % of 0.2; τ 2.0 → Blocked; field-like trace no longer reports ≈ 1.7 s.
- [ ] Implement; verdict copy: OK "Das Belüftungsloch ist frei.", Blocked "Die Box entlüftet zu langsam — ist das Loch frei? Die Messung läuft trotzdem weiter.", failed "Box-Check nicht gelungen — die Messung läuft mit Standardwerten weiter."
- [ ] Run tests → PASS; commit.

### Task 3: Speech-finished signal

**Files:** `guided/GuidedModels.kt` (`PromptEvent.Say.id: String? = null`, `GuidedTuning.speechFallbackS(text)`), `androidApp/.../ui/spirometry/PromptPlayer.kt`

**Interfaces:**
- Produces: `PromptEvent.Say(textDe, interrupt = true, id: String? = null)`; `PromptPlayer.drainFinished(): List<String>` (ids from `UtteranceProgressListener.onDone/onError/onStop`; when TTS is not ready, the id is reported finished immediately after the beep); `GuidedTuning.speechFallbackS(text: String): Double = (text.length / 12.0 + 1.0) * 2` capped at 20 s.

- [ ] Test `speechFallbackScalesWithText` in `GuidedPromptsDeTest`.
- [ ] Implement player listener with a `ConcurrentLinkedQueue<String>`.
- [ ] Commit together with Task 4 if the machine is the first consumer.

### Task 4: Open-circuit attempt machine

**Files:**
- Create: `shared/.../spirometry/guided/VentFlow.kt`
- Rewrite: `shared/.../spirometry/guided/GuidedAttemptMachine.kt`
- Modify: `guided/GuidedModels.kt` (prompts, tuning)
- Test: `commonTest/.../guided/GuidedTraceBuilder.kt` (vent model), rewrite `GuidedAttemptMachineTest.kt`, `VentFlowTest.kt`

**Interfaces:**
- Produces: `class VentFlow(tauS: Double) { fun next(tNs: Long, overHpa: Double): Double }` — q = p + τ·dp/dt with dp/dt from a 5-sample least-squares slope.
- Produces: `GuidedAttemptMachine(policy, referencePeakHpa: Double?, boxTauS: Double = DEFAULT_BOX_TAU_S, attemptTag: String = "a")` with `onSample(s): List<PromptEvent>`, `onSpeechFinished(id: String)`, phases `Prepare(zeroProgress)`, `Armed(waitedS)`, `ForcedExhale(sinceStartS)`, `ForcedInhale(sinceStartS)`, `Recovery(remainingS)`, `Done`, `Aborted`; `AttemptResult` unchanged.
- Produces (test): `GuidedTraceBuilder.ventFlow(durationS, tauS = 0.2, kLPerHpaS = 0.09, flowLs: (te) -> Double)` simulating `τ·dp/dt + p = Q/K`; `ventBlow(fvcL, pefLs, durationS)` and `ventInhale(volumeL, durationS)` built on it.

Tuning (`GuidedTuning`): `PREPARE_ZERO_TIMEOUT_S` 12, `ARMED_WAIT_S` 20, `FLOW_START_FRACTION` 0.10 (of refPeak), `FLOW_CONFIRM_S` 0.1, `INHALE_FLOW_FRACTION` 0.10, `EXHALE_END_PEAK_FRACTION` 0.03, `EXHALE_QUIET_S` 1.0, `EXHALE_MAX_S` 20, `INHALE_NEAR_ZERO_FRACTION` 0.05, `INHALE_SETTLE_S` 0.3, `FORCED_INHALE_WAIT_S` 5, `FORCED_INHALE_MAX_S` 8. Removed: tidal/max-inhale/early-blow/grace constants.

- [ ] Tests (each a `@Test`): `prepareZeroesThenArmsAfterSpeechWithStartTone`; `blowDuringAnnouncementIsIgnored`; `armsByFallbackWhenSpeechNeverFinishes`; `longExhaleIsNotCutEarly` (10 s blow → end ≥ 9.5 s after start); `exhaleEndedByInhaleMarksBothPhases`; `exhaleEndsOnFlowStopWithoutInhale`; `mouthOffSpikeAfterInhaleDoesNotRestartExhale`; `armedTimeoutRetriesThenAborts`; `noisyPrepareFallsBackToAverageZero`; `continuousPolicyEncouragesDuringBlow`.
- [ ] Implement machine; run tests → PASS; commit.

### Task 5: Conductor and field replay

**Files:** `guided/GuidedSessionConductor.kt`, tests `GuidedSessionConductorTest.kt`, new fixture `commonTest/.../guided/FieldSession20261129.kt` (attempt-1 raw trace + box check, consented)

**Interfaces:**
- Produces: `GuidedSessionConductor.onSpeechFinished(id: String)`; `boxTauS: Double` replaces `leakTauS`; release step = Say(verdict + "Mund weg vom Mundstück.", id) then settle 1 s near baseline after speech (timeout 16 s).

- [ ] Tests: full session happy path on vent traces (box check → 3 acceptable attempts → Complete); field box check yields τ < 0.5 s; field attempt-1 replay through `GuidedAnalysis` with markers set on the real blow (18.4–22 s) gives FVC > 0.
- [ ] Implement; run `./gradlew :shared:allTests` → PASS; commit.

### Task 6: Android screens and docs

**Files:** `GuidedMeasurementScreen.kt`, `SpiroSessionListScreen.kt`, `SpiroSessionDetailScreen.kt`, `SpiroResults.kt`, `docs/SPIRO_DEVICE_TEST.md`, `CLAUDE.md` (spirometry paragraph)

- [ ] Screen: drain `player.drainFinished()` into `conductor.onSpeechFinished` before each `onSample`; render new phases (Prepare: zero bar; Armed: "Tief einatmen, dann pusten" + waited s; exhale: seconds + live line; inhale; recovery).
- [ ] Labels: "Box-τ" instead of "Leck-τ", status text for `Blocked`.
- [ ] `./gradlew :androidApp:installDebug ktlintCheck :shared:allTests` → green; commit.
