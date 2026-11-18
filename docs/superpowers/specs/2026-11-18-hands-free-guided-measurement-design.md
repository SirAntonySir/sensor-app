# Hands-free guided measurement — design

*2026-11-18, brainstormed with Anton. Goal: get the app ready for physical-device
testing where the phone lies closed in a lunchbox with a mouthpiece and nobody
can touch it, and make the flow-volume diagrams from the guided measurement as
good as possible.*

## Intent

The test setup is a phone in a closed lunchbox ("Brotbox") with a mouthpiece.
The lid is closed for the whole session, so every step between the first tap
and the end of the session must work without touching the phone. Voice
prompts guide the person. The flow-volume diagrams come only from the guided
measurement (spirometry mode). They are the product of this round.

Success: one tap, close the box, run a full session with several attempts and
the box check, open the box, see every attempt's diagram, find old sessions
again, export raw data for analysis on the Mac.

## Goals

- A complete guided session runs hands-free after the start tap.
- A per-session **box check** (no volume factor): zero point plus a measured
  box leak, stored with the session.
- The analysis uses the measured leak to correct volumes, so loops close as
  well as the hardware allows.
- A session list with each session's diagrams, plus a user-initiated export of
  a session's raw data.
- The litre factor k can be entered later; all stored sessions then
  re-analyse from raw data automatically.

## Non-goals

- Exercises (Candle, Pinwheel, …). Not touched in this round.
- Determining k. There is no calibration pump or reference spirometer yet; k
  stays `DEFAULT_K_L_PER_HPA` and values stay labelled "unkalibriert".
- iOS UI for the measurement. Shared code stays shared; the screens are Android.
- Reference ranges, BTPS correction, trends.

## Anti-goals

- Any step that needs a tap between closing and opening the box.
- Forcing a loop closed or hiding the leak. The diagram shows what was
  measured after the documented correction.
- Raw health data leaving the phone without an explicit user action
  (DSGVO Art. 9). Export only via the system share sheet, started by the user.

## Current state (quality-pass, analysis v5)

- Session start: P0 preparation card needs one tap (fine, the box is still
  open). Each attempt then starts with blow-to-start (`StartGestureDetector`),
  2 s zeroing, tidal, max inhale, forced exhale, forced inhale, recovery.
- TTS/tone/haptic prompts, foreground service, keep-screen-on, screen pinning
  already exist (`GuidedMeasurementScreen`, `SpiroSessionService`).
- **Blocker:** after every attempt the `Feedback` phase waits for a "Weiter"
  tap (`GuidedSessionConductor.confirmFeedback`). The box would have to be
  opened between attempts.
- After "Fertig" the session's diagrams are gone from the UI; the Spirometry
  Lab lists sessions but shows no curves. Only the lab has a CSV share.
- Leak: not measured; the lip-leak check is suspended for windowed analyses
  (E3 open). `AttemptMeta` already carries `calibrationId` and
  `calibrationLPerHpa`.

## Approaches considered

- **A — fully hands-free session with a per-session box check (chosen).**
  Removes every tap inside the session, measures the leak each session and
  corrects for it. Most work, best diagrams; the box and lid fit still change,
  so a fresh leak value per session is worth the ~15 s.
- **B — only remove the blockers.** Auto-advance, session list, export; no
  leak measurement. Fastest, but loops stay open and nothing is learned
  about the box.
- **C — separate one-off calibration mode per box.** Shorter sessions, but
  the leak depends on how the lid sits that day, so a stored value goes stale.

Anton picked A.

## Design

### Session flow (hands-free after the tap)

```
Start card (box open) — tap "Start", close the box
→ Box check (once per session)
     zero: 2 s quiet
     leak: "Kurz in die Box pusten, dann Luft anhalten und die Lippen am Mundstück lassen."
           blow-to-start gesture builds overpressure, then hold ~3 s → pressure decay
     result spoken: ok / "Die Box verliert schnell Luft. Deckel und Mundstück prüfen."
→ Attempt n (existing machine: blow-to-start, zeroing, tidal, max inhale,
   forced exhale, forced inhale, recovery)
→ Feedback: result spoken ("Versuch 2 akzeptabel" / the main reason it was
   rejected), screen shows the diagram, auto-advance after a few seconds
→ Pause (existing; blow gesture can end the session as today)
→ … until the session evaluation is complete or the attempt cap is hit
→ Closing announcement ("Messung beendet, du kannst die Box öffnen")
→ Box open: results screen with all diagrams, unpinned, "Fertig"
```

- The box check reuses the start gesture: the bar fills with sustained
  overpressure, then the prompt asks the person to stop blowing and keep the
  lips sealed. The decay that follows is the leak measurement. (Builder's call
  whether this lives in a new conductor phase or a small dedicated machine.)
- A failed leak check warns and continues; the session is flagged. A box check
  that never gets its blow times out, is spoken, and the session continues
  without a leak value (analysis falls back to no correction).
- Feedback auto-advance: speak first, then wait a fixed time (my call: ~5 s
  after speech ends, tunable in `GuidedTuning`). No tap.
- Pinning/immersive stay on until the closing announcement.

### Leak model and correction

- Model: leak flow out of the box is proportional to box overpressure,
  `dV_leak/dt = V_box / τ`. Measure τ from the hold-phase decay
  (exponential fit of pressure above the zero baseline).
- Correction in the analysis: `V_corrected(t) = V(t) + ∫ V_box(t)/τ dt`,
  where `V_box` is the box volume relative to **ambient**, i.e. the zeroing
  baseline from `SignalProcessing.toSeries` — not the v4/v5 rebased volume.
  Integrate from the end of the attempt's zeroing over the whole attempt
  (the leak acts whenever the box is off ambient: below during the max inhale
  and forced inhale, above during the exhale). Then rebase as today. The same
  formula and sign convention therefore cover the inspiratory limb. Flow is
  re-derived from the corrected volume. *(Builder-check answer, my call:
  follows from the physics.)*
- Store τ (and fit quality) in the session metadata; attempts reference it.
  No τ → no correction (current behaviour).
- Cut-off: if the box check failed, or τ is below a minimum or the fit is
  poor (named constants in `GuidedTuning`), **no correction** is applied; the
  session is flagged and shows uncorrected curves with a note. A short τ makes
  the integral amplify noise and could close loops artificially, which the
  anti-goals forbid. *(My call.)*
- The live per-attempt score (spoken feedback, `SessionEvaluator`, session end)
  uses the same corrected analysis, so spoken and stored results agree.
  The live end-of-blow detection stays pressure-based and uncorrected. The
  lip-leak check (`QualityIssue.Leak`) stays suspended until real box data
  can tune it. *(My call.)*
- This changes metrics → bump `SPIRO_ANALYSIS_VERSION`. Old sessions without
  τ re-analyse exactly as before.
- Store the box-check raw samples alongside the attempts so τ can be re-fit
  later with a better model (E3).

### Results, history, export

- Session list (under Settings → Developer, next to "Geführte Messung"):
  date/time, number of attempts, accepted count, box-check result.
- Session detail: all attempt diagrams (best highlighted), key metrics per
  attempt, box-check τ, and an "Exportieren" action that shares a zip of the
  session folder via the system share sheet.
- The end-of-session screen and the session detail use the same composable.

### Factor later

- A developer setting "Liter-Faktor (L/hPa)" with a label/id.
- Rule, keyed on `calibrationId` *(builder-check answer, my call)*: every
  attempt today is stored with `calibrationLPerHpa = DEFAULT_K` and
  `calibrationId = null`. An attempt with `calibrationId == null` counts as
  uncalibrated regardless of its stored factor; when the setting is present,
  such attempts are analysed with the setting's factor and shown with the
  setting's id instead of the "unkalibriert" badge. Attempts recorded while the
  setting exists store its factor and id. An attempt with its own
  `calibrationId` always keeps its own factor.
- Nothing is rewritten on disk; curves are derived from raw data as today.

### Device-test readiness

- Debug build on the phone (`./gradlew :androidApp:installDebug`); the app id
  is `com.bluewinglabs.sensorapp`.
- A short test checklist in `docs/` (setup, what to say/do, where to find
  the export) so a session can be run and repeated the same way.

## Constraints

- Shared logic (conductor, leak fit, correction) in `:shared` commonMain,
  pure and tested with synthetic traces (existing trace builders).
- Health data stays local; export only via explicit share.
- ktlint, `:shared:allTests`, Android build green.

## Left to the builder

- Exact phase/state structure for the box check, thresholds and timeouts
  (named constants in `GuidedTuning`), fit method for τ.
- Exact wording of new prompts (German, in the style of `GuidedPromptsDe`).
- Screen layouts for the session list and detail (plain Material 3, like the
  existing spirometry screens).
- Zip format and file naming for the export.
