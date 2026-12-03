# Open-circuit guided measurement on a flow-meter box — design

*2026-11-29, brainstormed with Anton after the first real-box session on the Pixel 7a
(session `session-1781501563810`, 2 attempts, both rejected). Supersedes the attempt
flow and the leak model of `2026-11-18-hands-free-guided-measurement-design.md`; the
session history, export and hands-free shell from that design stay.*

## Intent

The first device session failed for two reasons that are about the manoeuvre, not
about bugs:

1. **The flow asks for breathing the box cannot support.** Tidal breathing and the
   maximal inhalation happen through the mouthpiece today. The box has no fresh-air
   supply, so neither works: the tidal breaths show up as ~4 s pressure plateaus of
   about +2 hPa and nothing else, the "deep inhale" is a −16 hPa suction with no
   volume behind it.
2. **The box is a flow meter, the code treats it as a volume meter.** The box has a
   deliberate vent hole. In the box check the pressure fell from +2.36 hPa to +0.64 hPa
   within 0.25 s after the blow stopped: the box time constant is ~0.2 s. Pressure is
   therefore essentially flow. The live machine assumes pressure ≈ volume: it ends the
   exhale when pressure "stops rising" — which on this box is every steady blow (attempt
   2 was cut at +15 hPa) — and it starts the exhale on any 0.5 hPa bump (threshold
   derives from the 5 hPa reference-peak fallback; real blows peak at ~15 hPa), so the
   window opened 4–5 s before the real blow. The stored τ of 1.66 s fitted the slow
   tail (air from mouth/lungs draining through the box while the lips stayed sealed),
   not the box.

The goal of this round: a guided attempt whose phases follow the person's breathing,
on a physical model that matches the box, so the flow-volume loop on the Pixel 7a is
meaningful.

## Goals

- **Open-circuit manoeuvre.** Calm and deep breathing happen off the mouthpiece in room
  air. Only at full inspiration does the person seal the mouthpiece, blow out forcefully
  and completely, then inhale forcefully through the mouthpiece (closing the loop), then
  take the mouth off.
- **Breath-driven phases.** No fixed phase windows. The exhale lasts as long as air
  flows; it ends when the person inhales again or flow stays near zero. The forced inhale
  ends when flow stops or the mouth comes off.
- **Armed after the prompt.** A blow only counts after the announcement has finished and
  a start tone has played.
- **Flow-meter model** in live detection and analysis: flow ∝ pressure (plus a small
  dynamic term from the box time constant), volume = ∫flow dt, one calibration factor.
- **Box check becomes a seal/vent check**; the volume does not depend on its τ.

## Non-goals

- Orifice nonlinearity (flow ∝ √p for a turbulent orifice). Phase 4 calibration with a
  calibration syringe decides whether a linear factor is enough; this round stays linear.
- Determining the calibration factor. Values stay "unkalibriert" with a placeholder default.
- iOS UI, exercises, trends, reference ranges, BTPS.
- Tidal-breathing measurement (it now happens off the mouthpiece and is not recorded).

## Anti-goals

- Any phase ending on a timer while the person is still blowing or inhaling.
- Counting a blow that starts while an announcement is still playing.
- Volumes that silently depend on a bad box-check fit.

## Approaches

Considered for live phase detection:

1. **Raw pressure with hysteresis.** Simple, needs no τ; reacts to "stopped without
   inhaling" only after the pressure has decayed.
2. **Leak-corrected flow with τ (chosen by Anton).** Flow estimate `q = p + τ·dp/dt`
   (in hPa, proportional to flow). Reacts within one sample to start/stop. Needs a τ;
   with the measured τ ≈ 0.2 s the correction term is small, so a missing or poor τ
   degrades gracefully to approach 1 (τ = 0 or a default).
3. **A second state machine beside the old one.** Rejected: duplicates ~400 lines and
   keeps a flow that is physically wrong for this box.

The flow-meter finding was confirmed by Anton after the choice; it makes approach 2
robust because τ is a small correction rather than the dominant term.

## Physical model (decided)

Box = compliance C behind a vent resistance R, τ = R·C ≈ 0.2 s on the current box.
Inflow from the mouth: `Q = C·dp/dt + p/R = (1/R)·(p + τ·dp/dt)`.

- **Live flow signal:** `q(t) = p(t) − p0 + τ·dp/dt` (hPa; p0 = per-attempt zero). dp/dt
  from a short smoothed difference (builder picks the window; ~3–5 samples at ~40 Hz).
- **Volume (analysis):** `V(t) = K · ∫ (p − p0) dt + K·τ·(p − p0)`, with K in
  **L/(hPa·s)** (= 1/R). Flow = dV/dt as today (differentiate, then smooth).
- **τ source:** the box check's fast decay (see below). If unavailable, `DEFAULT_BOX_TAU_S`
  (0.2 s). τ only scales the small dynamic term; K carries the volume.

## Attempt flow (decided)

Per attempt, all hands-free, driven by samples plus a "speech finished" signal:

1. **Prepare** — announcement (proposed text, builder may polish):
   "Mund weg vom Mundstück. Ruhig durchatmen. Beim Ton tief einatmen, so voll wie
   möglich, dann das Mundstück fest umschließen und so fest und lange wie möglich
   pusten." Zero point p0 is taken from the quiet box during this phase (mouth is off,
   box at ambient). If the box is not quiet, extend until it is (cap, then retry prompt).
2. **Armed** — only after the Prepare announcement finished: start tone, then wait for
   the blow. The person inhales as long as needed; the app does not observe the inhale.
   Blow onset = q above a start threshold that scales with the reference peak (see
   tuning). Waiting cap ~20 s → retry prompt (existing retry/abort pattern, max 2).
3. **ForcedExhale** — begins at blow onset (window lead as today). Encouragement
   prompts as today ("Weiter pusten!" respecting `PromptPolicy`, never cutting an
   announcement). **Ends** when either
   - q < −inhale threshold (the person inhales through the mouthpiece) → go to
     ForcedInhale with its start at this point, or
   - |q| < end threshold for 1 s (flow stopped) → end marker at the start of that
     quiet second; then ForcedInhale waits for an inhale.
   Hard cap `EXHALE_MAX_S` raised to ~20 s as a safety net only. No minimum duration
   (`LIVE_MIN_EXHALE_S` is removed; FET acceptance stays in the quality check).
4. **ForcedInhale** — prompt "Und jetzt sofort kräftig einatmen!" if not already
   inhaling. Starts at q < −threshold; **ends** when p is back within a near-zero band
   for ~0.3 s (inhale stopped *or* mouth off — indistinguishable and equivalent).
   Detection uses p, not q, for the end: removing the mouth makes p jump to 0 and q
   spikes positive, which must not read as a new exhale. No inhale within ~5 s →
   attempt kept without inhale limb (as today).
5. **Recovery** — "Mund weg, ruhig weiteratmen." Short (existing RECOVERY_S), then
   Feedback/Pause as today.

Removed: the in-box start gesture per attempt, in-box Zeroing per attempt, Tidal,
MaxInhale, the early-blow reroute (the armed wait replaces it), `INSTRUCTION_GRACE_S`
for gating (replaced by speech-finished).

## Speech-finished signal (decided)

`PromptEvent.Say` gets an id. The platform reports when an utterance finished
(Android: `UtteranceProgressListener.onDone/onError`; iOS later). The conductor/machine
receives `onSpeechFinished(id)` and arms only after the matching id. Fallback if no
callback arrives (TTS not ready, beep-only path): estimated duration from text length
with a cap, so the flow never hangs. Tests drive the callback explicitly.

## Box check (decided direction, details builder's)

Purpose changes from "measure τ for the volume" to "is the vent free and the box
otherwise tight, and what is τ for the small dynamic term".

- Keep the session-start box check flow (blow until bar full, stop, hold with sealed
  lips). The lips must stay sealed: taking the mouth off would open the mouthpiece as a
  second vent and make the decay faster than the box's own τ. The slow tail after the
  fast drop (air from mouth/lungs) is excluded instead.
- Fit only the fast part (first ~1 s after the peak, above a noise floor). Expected τ on
  this box ~0.1–0.3 s; at ~40 Hz that is few samples, so the fit must tolerate that
  (builder's call: log-linear on the samples above 10–20 % of the peak, or a direct
  time-to-1/e estimate).
- Verdicts: vent ok (τ in a plausible band), vent blocked / box too tight (τ much larger,
  e.g. > 1 s), check failed (no clean decay). The verdict is information; the session
  always continues and analysis falls back to `DEFAULT_BOX_TAU_S`.
- `LEAK_MIN_TAU_S = 3.0` and the R² gate as volume preconditions are removed.
- The hold can be short (~1.5 s after the peak covers several τ). The release step
  after it shrinks to "Mund weg vom Mundstück" plus a settle wait until the box is
  quiet; with a ~0.2 s vent there is no overpressure left to vent.

## Calibration and analysis versioning (decided)

- New unit for the developer factor: **L/(hPa·s)**. Settings label and validation change
  accordingly. Stored `test / 0.05 L/hPa`-style factors are legacy: v7 ignores factors
  whose unit is not L/(hPa·s) and labels those attempts "unkalibriert".
- `DEFAULT_K_L_PER_HPA_S` placeholder: builder sets it so a typical stored blow lands
  in a plausible range (anchor: attempt 2 of the field session, ~+15 hPa for ~3 s
  ≈ 45 hPa·s → ~4 L suggests ~0.09). Clearly marked as uncalibrated.
- Bump `SPIRO_ANALYSIS_VERSION` to **7**. Stored sessions re-derive from raw data with
  the flow model. Sessions recorded with the old closed-circuit flow stay viewable; their
  curves may be meaningless (they were measured with the wrong manoeuvre) — acceptable.
- Attempt meta keeps `exhaleStart/End`, `forcedInhaleStart/End`; add the τ used and the
  unit of the stored calibration factor. Schema stays backward compatible (old JSON
  must still decode — see `AttemptMetaCompatTest`).
- The v5 zero-point rebase ("volume zero at the last maximal inhalation") still works:
  before the blow the box sees no flow, so volume is flat at the start of the exhale.

## Tuning (builder's calls, constrained)

- Thresholds scale with a reference peak, as today. The fallback reference peak rises
  from 5 hPa to a value matching the measured box (~15 hPa) so the start threshold is
  not tripped by small bumps.
- Exhale end: |q| below a small share of the attempt's own peak q for 1 s. Start with
  ~2–3 % and verify against the two stored field attempts.
- All tuning constants keep their field-provenance comments.

## Testing

- Unit tests with synthetic traces generated **through the flow-meter model**
  (`GuidedTraceBuilder` gains a vent model: given a flow profile Q(t) and τ, produce
  p(t)). Cases: long exhale (>6 s) not cut early; exhale ended by inhale; exhale ended by
  flow stop; mouth-off spike after inhale does not start a new exhale; blow during an
  announcement is ignored until armed; armed timeout → retry.
- Replay the two stored field attempts (`attempt-0.csv`, `attempt-1.csv` of
  `session-1781501563810`, copied as test fixtures without personal data beyond the
  raw pressure trace) and assert markers land on the real blow.
- Box check: synthetic decay with τ 0.2 s fits within ±30 %; the field `boxcheck.csv`
  must not yield τ ≈ 1.7 s any more (its lips-sealed tail is excluded or flagged).
- Update `docs/SPIRO_DEVICE_TEST.md` to the new flow; a second device session is the
  acceptance test.

## Left to the builder

Exact smoothing windows, threshold shares, caps, prompt wording polish, how the
speech id is threaded through conductor and machine, fixture trimming, UI copy for the
new unit. Each choice gets a short comment where it is made.

## Also in this branch (not part of the design)

`SettingsScreen` was not scrollable on the Pixel 7a (litre-factor fields squashed to a
few pixels); fixed during the device test with `verticalScroll` + `imePadding`. Commit it
separately before this work.
