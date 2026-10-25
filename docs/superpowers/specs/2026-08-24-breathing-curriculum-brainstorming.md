# Breathing Curriculum — Brainstorming & Pressure-Test

**Date:** 2026-08-24
**Status:** Analysis / open decisions — *not yet a design spec*
**Source:** Full 9-unit curriculum specification provided by Anton (pasted in chat). This
document summarizes that spec, records a pressure-test of it, and tracks the decisions
that must be made before any implementation design begins.

> ⚠️ This is a working analysis artifact. The curriculum summary below is an
> *interpretation* of the source text (which contains typos and open `(?)` questions).
> Where the source is ambiguous it is flagged, not silently resolved. Nothing here is
> approved for build.

---

## 1. Context & current code state

Kotlin Multiplatform breathing-exercise app (Android + iOS) sharing engine/pipeline/
animation code from `:shared`. A barometer (or BLE pressure sensor) drives per-exercise
state machines; each exercise renders procedurally to a Compose `Canvas`.

**What already exists (foundation):**

- 6 engines: `Candle`, `Windmill`, `Dandelion`, `FloatBall`, `CountingBreaths`,
  `TimedBreaths` (`shared/.../engine/`).
- 4 procedural animations: candle, dandelion, floatball, pinwheel (drives windmill).
- Sensor pipeline: `SensorSource` → `BreathDetector` → engine `StateFlow` → shared Compose
  renderer (`ExerciseAnimationRouter` → `BreathRigView`). Prebaked exercise icons.
- **Model stubs that already anticipate this spec** (`model/Exercise.kt`): `Unit`,
  `Progression(noOfCompletions, difficulties)`, `ExerciseResult(inhale, exhale, capacity,
  duration)`. **Nothing reads or writes them yet.**

**What the sensor pipeline can actually produce** (`pipeline/BreathDetector.kt`):

- `delta` = instantaneous pressure minus a **running, resettable** baseline (hPa).
- `velocity = sqrt(2 · |Δp| · 100)` (Torricelli-style speed proxy).
- `trapezoidalIntegral(velocity, time)` helper → a "capacity"/"distance" proxy.
- Classifies each reading as `Exhale` / `Inhale` / `Idle` by a `MINIMUM_TOLERANCE` threshold.

**What does NOT exist yet (verified by grep):**

- No audio / beep / tone generation (all countdown+beep behaviour is unbuilt).
- No gyroscope / device-motion rotation input (needed for Unit 8/9 `4711+`).
- No results / history / improvement screen; no "racetrack" comparison UI.
- No shoulder / tummy / diaphragm breath-mode logic anywhere.
- No survey / onboarding / certificate features.
- No persistence: Supabase is a **dependency only**, no client wired; all state in-memory.

---

## 2. Curriculum summary (as interpreted)

Each unit = 3 exercises. A unit must be repeated **3× within one week** to unlock the next
unit, and is "completed" with a badge after more repetitions (**3 = bronze, 4 = silver??,
5 = gold** — thresholds unconfirmed). Most exercises run **3 rounds** of a
normal → shoulder → tummy structure (the "3-mode" exercises); the game-like exercises run
a fixed number of tries.

**Two result surfaces are described:**

1. **General improvement screen** — per exercise: the 3 best *daily average* results, the
   best 5 results with dates, and the *first-ever* result (baseline). "Racetrack"-style.
2. **Per-unit result screen** — graphs of averages (normal/shoulder/tummy) plus per-breath
   detail, and game data (tissue airtime, windmill/dandelion/sailboat/straw stats).

### Personalization dependency chain

Everything personalizes off **Unit 1**:

```
U1 in/out ──inhale time──► U2 4-0-4 timer, U2 4-1-5 timer, U3 4-2-5 timer …
          └─exhale time──► U1 tissue "couple of seconds" (= 3 × 0.8 × maxExhaleTime)
          └─exhale press─► U1 tissue "ideal pressure"    (= 0.8 × avgExhale)
U2 4-1-5 exhale press ────► U2 candle target (= avgExhale + 10%) ──► U3 dandelion target
U2 candle max press ──────► U2/U3 windmill upper limit
U2 4-1-5 exhale press ────► U2/U3 windmill lower limit
U4 4-2-5 exhale press ────► U4 sailboat optimal range (± ~10%)
```

### Units & exercises

| Unit | Ex 1 | Ex 2 | Ex 3 | New mechanics |
|------|------|------|------|---------------|
| 1 | Deep in/out (max, untimed) | 4-0-4 (timed) | Tissue (Taschentuch) | breath-mode machine, baseline capture, tissue game |
| 2 | 4-1-5 (7 breaths) | Virtual candle | Windmill | candle first-second speed, windmill range game |
| 3 | 4-2-5 | Windmill (as U2) | Dandelion | dandelion burst + sustained blow |
| 4 | 4-2-5 | Sailboat | Virtual candle | sailboat race vs previous round |
| 5 | 4711 (4in/7out ×11) | Tissue | Straw shooting | inhale-suck + discrete puff shots |
| 6 | 4-3-5 | Straw shooting | Virtual candle | **survey after round 3 (= onboarding survey)** |
| 7 | Dandelion | Straw shooting | Windmill | — (all reuse) |
| 8 | 4711+ (rotation) | Sailboat | Virtual candle | **gyroscope** rotation detection |
| 9 | 4711+ | Straw shooting | Dandelion | **certificate mailing**, **survey reminder +8 weeks** |

### Key per-exercise rules (condensed from source)

- **Deep in/out (U1):** 5 very deep breaths per mode (normal/shoulder/tummy), 3 rounds.
  Measurement starts at the first airflow-stop after the long start-beep. Captures the
  participant **baseline**. End-of-exercise 10→1 countdown (beep@2, long beep@1).
- **4-0-4 (U1):** timer = 80% of Unit-1 inhale time, rounded to nearest second (≈4s,
  "80% = safety line"). 5 timed breaths × 3 modes × 3 rounds.
- **Tissue (U1):** bin appears after "a couple of seconds" = `3 × (0.8 × maxExhaleTime)`.
  Ideal hold pressure = `0.8 × avgExhale`. Level band = ideal ±2%. Success (tissue in bin):
  time +10%, pressure +10%. Failure: time −5%, pressure −5%. 3 tries. Overtime: ideal rises
  2%/sec; 10s overtime → firework (`10s?`).
- **4-1-5 (U2):** inhale = Unit-1 inhale time (rounded), hold 1s, exhale "a little longer".
  7 breaths × 3 modes × 3 rounds.
- **Virtual candle (U2/U4/U6):** target = `avgExhale(4-1-5) + 10%`, measured over 1s.
  Hit in first 0.5s → candles ×2 **and** flame +20%; hit in second 0.5s → flame +20%; miss →
  flame −10%; 3 misses in a row → candles −1 (or if 1 candle, flame −10%). 7 rounds.
- **Windmill (U2/U3/U7):** optimal range = [exhale press of 4-1-5 … max press of candle].
  Hold optimal for 15s to win. After a win, ideal = `avg(round1) + 10%` ± 15%, and a sturdier
  windmill image appears (repeats +10% each win). 10–15s = free retry. 3 halts <10s in a row →
  pressure −20% + downgrade image; too fast → smoke 3s then burn (2s back-in-range stops smoke).
  7 tries. Between-try countdown `15s?`.
- **4-2-5 (U3/U4):** as 4-1-5 with 2s hold.
- **Dandelion (U3/U9):** first-seed target = `0.8 × (avg 1-s exhale press of U2 candle) + 10%`.
  First seeds fly when critical pressure reached in first second; further seeds keep flying while
  pressure ≥ 50% of the initial 1-s pressure; ends when out of breath or time (init 4s).
  Adaptation (count/pressure/time) via the tangled `(aka …)` rules — see Tier-3 findings. 7 rounds.
- **Sailboat (U4/U8):** optimal = `avgExhale(4-2-5) ± 10%?`. Race vs previous round −10%
  (round 1 = the 4-2-5 values). 5 blows = 1 round; 7 rounds. Winner = longer distance =
  higher avg pressure + lower amplitude, where `amplitude = mean_t (p(t) − mean p)²`.
- **Straw shooting (U5/U6/U7/U9):** inhale sucks ~2 balls/sec; exhale = discrete pressure
  spikes = shots. 50 shots/round, 5 rounds (250). Score ≈ `Σ Δpressure / #inhales`. Exact
  thresholds "need to be tried out".
- **4711 (U5):** 4s inhale / 7s exhale × 11, with shoulder + tummy modes.
- **4711+ (U8/U9):** as 4711 with upper-body rotation/bend (alternating L/R), beeps at 4s & 7s,
  gyroscope confirms the bend. 11 reps.

---

## 3. Pressure-test findings (tiered by blocking impact)

### Tier 0 — Foundational blockers (resolve before *any* exercise design)

- **T0.1 — Sensor cannot distinguish normal/shoulder/tummy breathing.** The barometer sees
  only mouth/airflow pressure; breathing *technique* is invisible to it. The Unit-1 result
  screen compares "normal vs shoulder vs diaphragm" as if measured. In reality these are just
  labels on three instructed sub-blocks. Must be accepted explicitly, or the comparison is
  scientifically meaningless. Recurs in every 3-mode exercise.
- **T0.2 — "Pressure" vs "velocity" vs "speed" vs "strength" are conflated.** Code exposes
  three distinct quantities (Δpressure, velocity = √Δp, ∫velocity·dt). Every target must be
  bound to exactly one. Until then the adaptive math is undefined.
- **T0.3 — "Baseline" is overloaded.** (a) sensor running zero-reference (exists, reset per
  session) vs (b) participant first-ever performance (feeds difficulty + improvement screen).
  Different names, different storage lifetimes required.
- **T0.4 — No persistence / history / auth — and the whole spec depends on it.** Daily
  averages, best-5-with-dates, first-ever baseline, "3× in a week" gating, rolling per-session
  difficulty all require durable, timestamped, per-user history. Prerequisite subsystem.
- **T0.5 — "What is a result" is undefined per exercise.** The improvement screen needs one
  comparable headline metric per exercise (+ definition of "daily average"). Also `ExerciseResult`
  (4 scalars) can't hold the per-breath detail the Unit-1 result screen wants — needs per-breath
  arrays.
- **T0.6 — Sensor feasibility for hard exercises is unproven.** Straw puffs, candle/dandelion
  sub-0.5s response may exceed a phone barometer's capability, likely forcing the BLE mouthpiece
  sensor for later units. Hardware decision gating Units 5–9. Candidate for a spike.

### Tier 1 — Baseline dependency chain

- **T1.1 — Unit 1 Ex1 is "untimed" but downstream derives *times* from it.** Ex1 must silently
  record inhale duration, exhale duration, and avg/max exhale pressure — but its spec only says
  "breathe as much as you can." The exact measurements Ex1 must capture are never listed. Root of
  the whole chain.
- **T1.2 — Which stored value feeds forward is undefined at every hop.** e.g. "max pressure from
  the candle" grows within *and* across sessions — last session? best ever? most recent?
- **T1.3 — Multiplicative drift, no clamps.** Dozens of ×0.8 / ×1.1 / −5% steps across 9 units
  with no global min/max sanity bounds. Targets can drift to impossible ranges.

### Tier 2 — Cross-cutting inconsistencies

- **T2.1 — "Stop after round three" boilerplate** pasted onto 5-, 7-, and 11-round exercises
  (candle 7, windmill 7, sailboat 7, 4711+ 11). The real abort rule needs stating once.
- **T2.2 — Breath/round counts drift** (U1 = 5, U2/U3 = 7, 4711 = 11) with no stated principle.
- **T2.3 — Inconsistent terminology** ("set" / "round" / "subunit" / "rep" / "try"). Needs a
  canonical glossary, e.g. *Breath ⊂ Mode-block ⊂ Round ⊂ Session*.
- **T2.4 — Countdown/beep spec varies** across the doc, and no audio exists. Define one reusable
  countdown + beep contract.
- **T2.5 — Two result screens** (improvement vs per-unit) never reconciled for data/navigation.
- **T2.6 — Abort/save semantics** ("like save in a game") undefined: does stopping save partial
  results? count as a completion?

### Tier 3 — Notable per-exercise gaps

- **T3.1 — U1 Ex1:** "5-sec countdown so you know you're finished" contradicts "breathe as much
  as you can" (untimed). Start-countdown only, or per-breath timer? Define the breath-boundary
  detector (airflow-stop → breath counted).
- **T3.2 — U1 tissue:** upper escape bound undefined ("flies off the top" — how far above ideal?).
- **T3.3 — U2 4-1-5:** exhale length — fixed 5s or `inhale + 1`? "a little longer" is not a number.
- **T3.4 — U2 candle:** "measures for 1 sec" — peak or mean? "reached within 0.5s" — instantaneous
  crossing or sustained?
- **T3.5 — U3 dandelion:** adaptation rules conflate count/pressure/time via `(aka …)`
  equivalences. Needs a clean rewrite separating the three axes.
- **T3.6 — U4 sailboat:** "ends after 5 breaths" vs "7 rounds" (round = 5 breaths). Distance
  function (pressure + amplitude → distance) never defined; only amplitude is.
- **T3.7 — U5 straw / 4711:** discrete-puff detection risk (see T0.6). 4711 = 11 × 11s breaths ×
  3 modes × 3 rounds ⇒ very long/fatiguing session — feasibility check.
- **T3.8 — U6:** "survey after round 3 (same as onboarding)" — no onboarding/survey defined.
- **T3.9 — U8 4711+:** gyroscope "bend detected" thresholds undefined; ergonomics of holding phone
  while bending unclear; DEBUG mock sensor has no gyroscope.
- **T3.10 — U9:** "certificate mailing" (email + backend + PDF) and "survey reminder +8 weeks"
  (scheduling/notifications) are whole subsystems named in one line each.

### Tier 4 — Author's own open `(?)` questions (decide via calibration/playtest)

Tissue firework threshold (10s?); windmill averaging window (1s?) and between-try countdown
(15s?); sailboat tolerance (±10%?, "needs testing", twice); straw breaths (7?) and "exact pressure
values need to be tried out"; badge thresholds (3 bronze / 4 silver?? / 5 gold).

### Tier 5 — Meaning-changing typos (rest harmless)

"After those **p** breaths" → 5; "**id** should go up 2%/sec" → *ideal*; "revered as 4sec" →
*referred*; "**decthe** time" → *decrease the*; press "**stot**" → *stop*.

---

## 4. Open Decisions register

| ID | Decision needed | Status |
|----|-----------------|--------|
| D-01 | Accept that normal/shoulder/tummy are *instructed labels*, not measured techniques? (T0.1) | OPEN |
| D-02 | Bind each exercise target to Δpressure / velocity / integral (T0.2) | OPEN |
| D-03 | Naming + storage for sensor-baseline vs participant-baseline (T0.3) | OPEN |
| D-04 | Persistence/auth backend approach (Supabase vs local-first) (T0.4) | DECIDED — local-only; Supabase and Ktor were removed (health data stays on-device, DSGVO Art. 9). See `2026-09-29-unified-data-backbone-design.md`. |
| D-05 | Define the single headline metric + "daily average" per exercise; extend data model for per-breath detail (T0.5) | OPEN |
| D-06 | Barometer vs BLE mouthpiece as primary input (spike) (T0.6) | OPEN |
| D-07 | Exact measurements Unit-1 Ex1 must capture (feeds whole chain) (T1.1) | OPEN |
| D-08 | Which stored value feeds each downstream hop (last/best/recent) (T1.2) | OPEN |
| D-09 | Global min/max clamps on adaptive targets (T1.3) | OPEN |
| D-10 | Canonical glossary (breath/mode-block/round/session) + one countdown-beep contract (T2.3, T2.4) | OPEN |
| D-11 | Abort/save semantics: partial results? completion credit? (T2.6) | OPEN |
| D-12 | Badge/unlock rules: "3× in a week" window semantics + bronze/silver/gold thresholds (T4) | OPEN |

---

## 5. Recommended next steps

1. Resolve the **Tier-0 blockers** (D-01…D-06) — they unlock everything downstream. Best done
   one decision at a time.
2. Consider a **sensor-feasibility spike** (D-06) early, since it changes what's buildable in
   Units 5–9.
3. Then lock the **Tier-1 chain** (D-07…D-09).
4. Only then decompose into per-slice specs. **Unit 1 is the natural first vertical slice** — it
   forces building the reusable machinery (breath-mode state machine, baseline capture, audio
   countdown, results screen, persistence) exactly once.
5. Defer Tier-4 numeric tolerances to calibration/playtesting.
