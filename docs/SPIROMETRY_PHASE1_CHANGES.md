# Spirometry Phase 1 — What We Changed, in Plain Language

*Branch `spirometry-phase1`, September 2026. Based on the spec in
`docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf`.*

## The one-paragraph version

The app can now act as a simple lung-function lab. Put the phone in the sealed
box, open the new **Spirometry lab** screen (Settings → Developer), press
"Record attempt", blow, press "Stop" — and the app saves the raw pressure
recording to a file, computes the standard lung values (FVC, FEV1, Tiffeneau
index, peak flow and friends), checks whether the blow was good enough by the
rules in the medical spec, and lets you share the raw data as a CSV file. None
of this touches the existing breathing-game exercises — the spirometry mode is
deliberately a separate part of the app.

## What changed, piece by piece

### 1. Better timestamps on every sensor reading
Before: each pressure reading was stamped with the phone's wall clock, which
can jump around (time sync, timezone). Now every reading also carries the
sensor chip's own nanosecond clock, which only ever counts forward. For
measuring things like "how much air in exactly one second", that precision
matters. Nothing about the existing exercises changed — they keep using the
old timestamp.

### 2. A "fast mode" for the sensor
The breathing games read the barometer about 50 times per second. For
measurements, the app now asks Android for the *fastest* rate the chip can
deliver. The spec wondered whether the real rate is ~40 Hz and whether samples
arrive in batches — the lab screen now shows exactly that (average rate,
gaps, and a "batched share" number), so this open question can be answered by
just looking at the screen.

### 3. A recording buffer that does nothing but record
While you blow, the app only appends readings to a simple in-memory list
(a ring buffer, ~5 minutes of headroom). No math happens during recording —
that's a rule from the spec, so no samples get lost to a busy CPU.

### 4. Saving attempts to disk, permanently and completely
Every attempt (one blow) is saved as two files in the app's private storage:
- `attempt-N.csv` — the raw recording, two columns: timestamp + pressure.
- `attempt-N.meta.json` — the context: when, which sensor, which phone,
  app version, which version of the analysis math, which calibration factor,
  and the ambient pressure at the time.

Attempts are grouped into sessions (folders). **Failed attempts are saved
too** — the spec insists on this, because raw data can always be re-analyzed
later with better math, but data never saved is gone forever. Everything stays
on the phone (health data, GDPR) — nothing is uploaded anywhere.

### 5. The math (the biggest new piece)
A pure calculation library, fully covered by automated tests, turns a raw
pressure recording into the numbers a doctor would recognize:

- **Pressure → volume:** in a sealed box, the pressure rises in proportion to
  the air you blow into it. One constant (`k`) converts "pressure rise" into
  "liters". **This constant is currently a placeholder** — real values need
  the calibration mode planned for a later phase. Importantly, the
  **FEV1/FVC ratio (Tiffeneau index) doesn't depend on calibration at all**,
  so it's already trustworthy.
- **Volume → flow:** how fast the air is moving, smoothed to tame sensor noise.
- **The metrics:** FVC (total exhaled volume), FEV1 (volume in the first
  second, using the standard "back-extrapolation" method to find the true
  start of the blow), FEV1/FVC, PEF (peak flow — flagged as approximate,
  because at ~40 Hz the true peak gets slightly clipped), FEF25-75, FET
  (blow duration), BEV (how hesitant the start was), and plateau detection
  ("did the exhale really finish?").

### 6. Quality checking, with the spec's exact wording
After each attempt, the app judges it by the rules in spec section 5:
hesitant start, cough in the first second, blow too short, air leak, and
too-little-effort. Bad attempts are rejected (but still saved!), and the
feedback shown is the exact German coaching text from the spec — e.g.
"Beginnen Sie kräftiger — sofort nach dem Einatmen ausstoßen." — always
phrased as advice, never as an error message.

There's also a session-level judge: at least 3 acceptable attempts, the two
best values within 150 ml of each other, at most 8 attempts per sitting —
again straight from the spec.

### 7. The Spirometry lab screen (Android, developer-only for now)
Settings → Developer → **Spirometry lab**. It has one button: record/stop.
After each attempt it shows the sampling-rate diagnostics, the computed
metrics, the quality verdict with the German feedback lines, and the list of
saved sessions with a share button for the raw CSV (for the clinical partners
and for checking against a reference spirometer).

## What is deliberately NOT in this phase

- The guided measurement flow with voice prompts, countdowns and the
  blow-to-start gesture (Phase 2 — waiting on the speaker-in-the-box test).
- Charts: the live flow-volume loop and trend views (Phase 3).
- The calibration mode and personal data like age/height (Phase 4).
- iOS: the shared code all compiles for iOS, but the lab screen and a
  session recorder for iOS come later (the iOS barometer's real sampling rate
  needs measuring first).

## Honest caveats

- Absolute liter values are **uncalibrated** until the calibration mode
  exists — treat them as relative numbers. Ratios are fine.
- PEF is systematically a bit low at this sampling rate (the spec says so
  too — it's labeled "orientierend").
- The "blow duration" (FET) currently measures until the recording goes
  quiet, so on a long recording it reads long; the guided flow in Phase 2
  will fix this by defining exactly when a manoeuvre starts and ends.
- This is a screening/curiosity tool, **not a medical device** — no
  diagnostic interpretation is shown, per the spec.

## Where the code lives

- `shared/.../spirometry/capture/` — recording buffer
- `shared/.../spirometry/store/` — file formats + session storage
- `shared/.../spirometry/analysis/` — all the math and quality rules (+ tests
  in `shared/src/commonTest/.../spirometry/`)
- `androidApp/.../ui/spirometry/SpirometryLabScreen.kt` — the lab screen
- Plan + full task history: `docs/superpowers/plans/2026-09-16-spirometry-mode-phase1-data-and-analysis.md`
