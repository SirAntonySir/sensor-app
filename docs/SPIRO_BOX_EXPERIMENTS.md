# Spirometry Box Experiments — Protocol

Answers the open points in spec §10
(`docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf`).
Everything here runs against the existing **Spirometry lab** screen
(Settings → Developer → Spirometry lab) on `main` — no code changes needed.
Record results directly in the tables below and commit.

General setup for all experiments: phone in the sealed box, screen on,
lab screen open. "Quiet" means: box closed, nobody touching it, no airflow.

---

## E1 — Sampling-rate reality check (spec §10, points 1–2)

**Question:** Is the delivered rate really ~40 Hz, and do samples arrive as a
true stream or in batches with interpolated timestamps?

**Procedure**

1. Box closed, quiet. Press **Record attempt**, wait ~30 s, press **Stop attempt**.
2. Read the *Sampling* card: `n`, `mean … Hz`, min/max interval, `batched share`.
3. Repeat once with the box **open** (phone on the table) — same steps.
4. If a second Android device is available, repeat 1–2 on it (the spec asks
   whether the rate is device-specific).

**Interpretation**

- `batched share` ≈ 0 % → true streaming; timestamps are trustworthy per-sample.
- `batched share` noticeably > 0 % → the sensor hub delivers bursts with
  interpolated timestamps. Not fatal (integrals are unaffected), but PEF and
  FEV1 get slightly noisier; note the number in the analysis assumptions.
- Large max-interval outliers (≫ 2× mean interval) → dropped samples; check
  whether the screen was dimming or another app was in the foreground.

**Results**

| Date | Device | Condition | n | mean Hz | min/max interval ms | batched share | Notes |
|------|--------|-----------|---|---------|---------------------|---------------|-------|
|      |        | box closed |  |         |                     |               |       |
|      |        | box open   |  |         |                     |               |       |

---

## E2 — Speaker-in-box interference (spec §10, point 3 — **gates Phase 2 audio**)

**Question:** Do voice prompts from the phone's own speaker disturb the
pressure signal inside the closed box?

**Procedure**

1. **Baseline:** box closed, quiet. Record ~15 s, stop. **Share** the CSV to
   yourself (this is attempt A).
2. **Audio:** box closed, quiet, but with speech playing from the phone
   speaker at the volume Phase 2 prompts would use — e.g. a voice memo,
   TTS from any app, or a podcast, started just before closing the box.
   Record ~15 s while it plays, stop. Share the CSV (attempt B).
3. Repeat step 2 once at maximum volume (attempt C) to find the ceiling.

**Analysis** — compare the pressure noise of A vs. B/C. Quick check on the Mac:

```bash
# stddev of the pressure column of a shared attempt CSV
awk -F, 'NR>1 {n++; s+=$2; ss+=$2*$2} END {m=s/n; printf "n=%d stddev=%.5f hPa\n", n, sqrt(ss/n-m*m)}' attempt-N.csv
```

**Decision rule for Phase 2**

- B ≈ A (audio adds no visible noise) → prompts may play continuously during
  the manoeuvre, as the spec prefers ("Ansporn über die volle Dauer hörbar").
- B ≫ A (audio visibly pollutes the trace) → announcements only in measurement
  pauses; during the forced exhale use short beeps/haptics instead.
  (The spec explicitly allows this fallback: "Notfalls Ansagen nur in Messpausen.")

**Results**

| Attempt | Condition | stddev (hPa) | Verdict |
|---------|-----------|--------------|---------|
| A | quiet baseline | | |
| B | speech, prompt volume | | |
| C | speech, max volume | | |

Decision: _(continuous prompts / prompts only in pauses)_ — feeds the Phase 2 plan.

The `PromptPolicy` default lives in `AndroidAppSettings` (`ContinuousCoaching`); flip it there when this experiment decides.

---

## E3 — Box leak time constant (optional, informs quality thresholds)

**Question:** How fast does the sealed box lose overpressure? The Leak quality
check and FVC end-detection assume the box holds pressure over a ~10 s manoeuvre.

**Procedure:** exhale into the box's mouthpiece to build clear overpressure,
seal/hold, record ~30 s without breathing, stop, share the CSV. Plot or eyeball
the decay: time for the overpressure to fall to half.

**Result:** half-life ≈ ____ s. If this is short (comparable to a manoeuvre),
the Leak threshold in `QualityChecker` needs loosening and FVC will read low —
note it in the Phase 2/4 planning.

---

## E4 — Reference spirometer pairing (spec §10, point 4 — feeds Phase 4 calibration)

Whenever access to a certified spirometer exists: perform paired manoeuvres
(same person, same sitting — once on the reference device, once into the box),
share each box CSV, and name the files
`YYYY-MM-DD-<person>-<attempt>-box.csv` alongside the reference readout
(FVC/FEV1/PEF as reported by the device). Even 2–3 pairs give a first real
`k` (L per hPa) to replace `DEFAULT_K_L_PER_HPA`, and validate the Tiffeneau
index end-to-end.

---

## Follow-ups from the Phase 2 final review (decide with first box data)

- **E1 addition — achievable inhale drop:** during a guided attempt, note how far
  below baseline the P4 max-inhale actually pulls (hPa). The machine requires
  10 % of the reference peak (`INHALE_DROP_FRACTION`). *Update 2026-09-29:* the
  abort-collision half of this item is RESOLVED — a sustained blow in P3/P4 now
  reroutes into the forced exhale instead of aborting (field sessions 18:22 and
  18:36 proved the collision). The inhale-depth number is still wanted to sanity
  check `INHALE_DROP_FRACTION`.
- **E3 leak model (now blocking guided quality):** the box loses pressure while
  air still flows, which (a) broke the model-flow manoeuvre-end detection and
  (b) tripped the lip-leak check. Interim fix v3: with an exhale-window hint the
  window end IS the manoeuvre end, and the leak check is suspended for guided
  analyses. E3's half-life number is needed to build a real leak model that can
  tell a box leak from a mouthpiece leak and re-enable the check.
- **FVC zero-point rebase:** guided manoeuvres start from a below-baseline
  inhale, but the analyzer measures volume from the zeroing baseline — guided
  FVC is systematically low by the inhaled-from-box fraction and inhale-depth
  variance feeds the 150 ml repeatability check. Once box data shows the
  magnitude, rebase FVC to the exhale-window start (requires a
  `SPIRO_ANALYSIS_VERSION` bump; stored raw data can be re-analyzed). Until
  then, treat guided volumes as tuning data, not study results.
  *Update 2026-10-15:* DONE in `SPIRO_ANALYSIS_VERSION` 4 — windowed analyses
  measure volume from the volume minimum between window start and PEF, and
  FVC/FEF25-75 ignore samples before the window. The k caveat still applies.
  *Update 2026-10-25:* v5 — the zero point is the LAST inhale before the blow
  (first device sessions had a short exhale + partial re-inhale before the
  real blow, which inflated FVC by the re-inhaled gap).

---

## Remaining §10 decision (no experiment)

Whether the mode is used only under supervision in a study or also for
self-measurement is an organisational/regulatory call, not a technical one —
park it until E1/E2 results and the Phase 2 flow exist.
