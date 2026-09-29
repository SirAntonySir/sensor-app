# Spirometry Phase 2 — Guided Measurement Flow — Design

*Approved in brainstorming 2026-09-29. Implements spec §3 (Ablauf der geführten
Messung), §4 (Bedienung bei geschlossener Box) and the session rules of §5 of
`docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf`.
Builds directly on Phase 1
(`docs/superpowers/plans/2026-09-16-spirometry-mode-phase1-data-and-analysis.md`).*

## Decisions taken during brainstorming

- **Audience: study-ready.** The full §3/§4 flow — voice prompts,
  blow-to-start, keep-screen-on, foreground service, immersive mode, screen
  pinning — usable by a supervised proband without touching the phone.
  Entry stays under Settings → Developer until validated.
- **Audio parameterized, not blocked.** The E2 speaker-in-box experiment
  (`docs/SPIRO_BOX_EXPERIMENTS.md`) has not run. A `PromptPolicy` switch
  (`ContinuousCoaching` | `PausesOnly`) is designed in; its default flips
  when E2 answers the question. Nothing else waits on E2.
- **Architecture: shared conductor, platform shell.** All flow logic in
  `commonMain`, fully unit-testable against synthetic traces; Android renders
  state and plays prompts. iOS later reuses the machine untouched.
- **Whole-session conduct.** The flow runs a complete §5 session (≥ 3
  acceptable attempts, 150 ml repeatability, 30 s pauses, max 8 attempts),
  not single manoeuvres.
- **German only**, spec strings verbatim, structured so a second locale is an
  add. **Android only** in this phase (matches Phase 1; iOS capture parity is
  a Phase 4 concern).

## Non-goals

- No flow-volume-loop overlays, volume-time chart or trend views — Phase 3
  (§6). P5 shows only a minimal live line.
- No calibration mode, person data or BTPS correction — Phase 4 (§8, §2).
- No diagnostic interpretation anywhere (§9).
- No Supabase / sync — health data stays local (§9, DSGVO Art. 9).

## 1. State machine & signals

`GuidedSessionMachine` in `shared/src/commonMain/.../spirometry/guided/`.
Pure Kotlin: consumes `(SpiroSample, clock)`, emits `GuidedState` +
`PromptEvent`s. Phases are a sealed `GuidedPhase` hierarchy; transitions are
signal-driven, never fixed timers, except where the spec itself specifies a
timer (P2: 2 s, P6: 5 s, inter-attempt pause: 30 s).

| Phase | Behaviour | Transition |
|---|---|---|
| P0 Vorbereitung | Static card: sit upright, seal mouthpiece, close box, dizziness warning (§9 Sicherheitshinweis). Only phase with a tap. Shown once per session. | User confirms |
| P1 Bereitschaft | Blow-to-start bar via `StartGestureDetector`: ≥ 2 s sustained overpressure above ~25 % of the user's typical peak measurement overpressure (§4: "20–30 % des späteren Messdrucks"). That peak reference is bootstrapped on first run by a one-off exhale (§8) and stored; later sessions refresh it from the best attempt. Bar fills with hold progress and **drains gradually** on interruption (§4). A bar that will not fill is the §4 leak/sensor self-check. | Bar full → confirm tone + haptic → P2 |
| P2 Nullabgleich | 2 s quiet window; captures the reference (baseline) pressure. No announcements (§3). A non-quiet window restarts rather than accepting a bad baseline. | 2 s of quiet elapsed |
| P3 Ruheatmung | "Atmen Sie ruhig und normal weiter." Counts breath cycles via zero-crossings of the smoothed pressure oscillation. | 3–4 cycles detected |
| P4 Maximale Einatmung | "Jetzt so tief einatmen wie möglich." Inhaling from the closed box pulls pressure below baseline; a sustained minimum (~0.4 s stable) is the §3 "Plateau im Signal". | Inhale plateau |
| P5 Forcierte Ausatmung | "Ausstoßen! Weiter! Weiter!" re-fired every 1.5 s (policy-dependent, see §2 below). Live capture continues. | ≥ 6 s since exhale start **or** live plateau heuristic (< 25 ml-equivalent gain in the last second) |
| P6 Erholung | "Sie können normal weiteratmen." | 5 s |
| P7 Rückmeldung | Stop capture → persist → offline analysis → quality feedback (§5 wording verbatim) → evaluator verdict. | User confirms / pause elapses |

The P5 live plateau heuristic is **transition-only**: official numbers come
exclusively from the offline analyzer on stored data. The §7 layer rule
(capture computes nothing, analysis never runs live) is preserved — the
machine's live logic drives UI transitions, not results.

**Abort without opening the box (§4)** — *field-revised 2026-09-29:* the
original design read a sustained blow in the calm phases as an abort gesture;
real sessions showed users blow early out of eagerness, and the "abort"
silently ate genuine attempts. A sustained strong blow during P3/P4 now
reroutes INTO the forced exhale (start marked at blow onset, §7-clean); the
blow-abort gesture remains only in the inter-attempt pauses, and in-attempt
abort is the hardware back button / leaving the screen.

**Tuning constants** (gesture threshold %, hold duration, quiet tolerance,
cycle count, plateau windows) are named constants in one place; E1 results and
first box sessions may adjust them. Adjusting a constant is not a design
change.

## 2. Prompt system

The machine emits **prompt events as data**; platforms render them.

- `sealed class PromptEvent`: `Say(textDe)`, `Tone(kind: Countdown | Start |
  Confirm)`, `Haptic(kind)`.
- `PromptPolicy` (`ContinuousCoaching` | `PausesOnly`) is a machine
  constructor parameter, default read from settings. It changes exactly one
  behaviour: whether P5 emits `Say("Weiter! Weiter!")` every 1.5 s or a short
  encouragement `Tone`. All other announcements happen in calm phases and are
  identical in both modes. Flipping the default after E2 is a one-line change.
- **Android `PromptPlayer`:** native `TextToSpeech`, German locale (§4
  explicitly wants native synthesis), `ToneGenerator` for beeps,
  `VibratorManager` for haptics. TTS init failure degrades to tones + text —
  the flow never blocks on audio.
- **Every announcement is also on-screen text** (§4: usable without sound):
  `GuidedState` carries the current instruction string; TTS is additive.
- Strings live in one shared object (`GuidedPromptsDe`). *Field revision
  2026-09-29:* after the first real box session the terse §3-verbatim
  announcements proved confusing mid-manoeuvre; the instruction texts were
  rewritten to explicit mouthpiece-referencing coaching (user decision) and
  supersede the §3 wording (§5 feedback strings stay verbatim). Repeat/
  encouragement prompts are marked non-interrupting so they never cut off a
  running announcement.

## 3. Session conduct & persistence

A conductor above the per-attempt machine, reusing Phase 1 end to end:

- **Loop:** `startSession` → attempt (P0 only first) → persist via
  `SpirometrySessionStore` → `ManoeuvreAnalyzer` → `QualityChecker` → §5
  feedback → `SessionEvaluator`: *needs more* (enforced 30 s pause with
  visible countdown → P1), *complete* (two best FVC and FEV1 within 150 ml,
  ≥ 3 acceptable), or *hard stop with notice* at 8 attempts. Rejected
  attempts are persisted like all others.
- **Metadata additions (all optional/additive;** the store's
  `ignoreUnknownKeys` keeps old sessions readable**):** `AttemptMeta` gains
  `guided: Boolean = false`, `exhaleStartNs: Long? = null`,
  `exhaleEndNs: Long? = null` — the machine's live-detected manoeuvre window.
  The offline analyzer accepts this window as an **optional hint** to bound
  the manoeuvre, fixing the known Phase 1 caveat that FET reads to
  end-of-recording. Live detection decides nothing about the numbers; it only
  tells the analyzer where to look.
- **Session end:** conductor writes `bestAttemptIndex` into `SessionMeta`
  (field exists, currently unused) and shows a compact summary: per-attempt
  acceptability, best FVC/FEV1/Tiffeneau, repeatability verdict. Fuller
  visualization is Phase 3.

## 4. Android shell, robustness

- `GuidedMeasurementScreen` (Compose, `androidApp/.../ui/spirometry/`), next
  to the lab screen, reached via Settings → Developer. Renders `GuidedState`:
  instruction text, P1 fill-bar, P3 breath curve, P4 filling circle, minimal
  live flow-volume line in P5 (plain Canvas — not the Phase 3 chart), P7
  feedback + pause countdown.
- **§4 plumbing:** foreground service (type `specialUse`; the `health` type
  drags in sensor permissions we don't need) keeps capture alive;
  `FLAG_KEEP_SCREEN_ON` set for the session, cleared after; immersive mode
  hides status/nav bars; screen pinning via `startLockTask()`, tolerating the
  user declining the confirmation prompt.
- **Robustness:** interruption (call, `onStop`) aborts the current attempt
  cleanly — captured samples are still persisted and marked rejected. After
  process death, the persisted session folder is picked up on relaunch
  (corrupt-tolerant discovery already exists); the session can be finished or
  closed. Sensor dropout mid-attempt → on-screen abort notice, never a crash.

## 5. Testing

- **commonTest, machine:** synthetic sample streams through every transition —
  gesture hold/drain, non-quiet P2 restart, breath-cycle counting,
  inhale-plateau arming, both P5 end conditions, abort gesture recognized in
  calm phases only. `SyntheticManoeuvre` from Phase 1 is the workhorse.
- **commonTest, conductor:** fake store; verifies the 30 s pause, the
  8-attempt cap, evaluator integration, and the new meta fields.
- **commonTest, prompts:** the two `PromptPolicy` modes differ only in P5's
  events.
- **Analyzer window hint:** existing `ManoeuvreAnalyzerTest` gains cases where
  the hint bounds a long recording and FET comes out right.
- **Android shell:** kept thin; emulator runs with the mock source (the DEBUG
  simulated-sensor path exists) cover it manually. On-device validation at
  the box follows the experiment protocol.

## Dependencies & open items

- **E1/E2 results** (`docs/SPIRO_BOX_EXPERIMENTS.md`) tune the gesture
  threshold and set the `PromptPolicy` default. Neither blocks
  implementation.
- TTS on-device quality/latency of German voices should be sanity-checked
  early in implementation (first Android task), since §3's cadence
  ("alle 1,5 s") assumes short utterances.
