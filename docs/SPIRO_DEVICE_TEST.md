# Spirometry device test: hands-free guided measurement

Checklist for a real-box session with the hands-free guided measurement
(branch `hands-free-measurement`, analysis version 7, open-circuit flow on the vented
box — design `docs/superpowers/specs/2026-11-29-open-circuit-flow-meter-design.md`). The
phone lies in a closed lunchbox with a mouthpiece and a deliberate vent hole; nobody can
touch it between the start tap and the closing announcement. Calm and deep breathing
happen OFF the mouthpiece; the mouthpiece is only for the forced blow and the forced
inhale right after it. UI and prompt texts below are German and quoted verbatim from
`GuidedPromptsDe` (`spirometry/guided/GuidedModels.kt`) and the Android screens.

## 1. Install

```bash
./gradlew :androidApp:installDebug
```

- App id: `com.bluewinglabs.sensorapp`.
- A **debug** build is required: the Developer section in Settings only exists there.
- The phone needs a barometer. Without sensor data the screen shows
  "Keine Sensordaten — Box und App prüfen."

## 2. Before the box is closed

1. Settings -> Developer -> **Liter-Faktor (L/(hPa·s))**: optional. Enter a "Kennung" and a
   "Faktor (L/(hPa·s))", then "Speichern". Without a factor every value is shown as
   "unkalibriert" (placeholder default, indicative only). Factors saved before v7 (L/hPa)
   are ignored. The factor is read once when the guided screen opens. "Entfernen" clears it.
2. Settings -> Developer -> **Geführte Messung**. The preparation screen reads:
   "Aufrecht hinsetzen, Box schließen. Durch das Mundstück nur pusten und kräftig einatmen,
   sonst den Mund weglassen. Beim forcierten Manöver kann Schwindel auftreten."
3. Put the phone in the lunchbox, mouthpiece connected, lid closed.
4. Tap **"Los geht's"** (the only tap). Screen stays on, goes immersive and is pinned.

## 3. What the person hears and does, in order

1. **Box check** (mouthpiece sealed):
   - "Box jetzt schließen. Der Box-Check beginnt gleich." Close the lid now; the check waits
     at least 5 s and for 2 s of quiet pressure (at most 20 s) so the lid does not skew it.
   - "Kurz die Luft anhalten — zwei Sekunden Nullabgleich."
   - "Box-Check: gleichmäßig in das Mundstück pusten, bis der Balken voll ist."
   - "Stopp — Luft anhalten, Lippen am Mundstück lassen." Stop blowing; the box empties
     through the vent. The check ends ~0.5 s after the pressure is gone.
   - Verdict plus release, one utterance: "Das Belüftungsloch ist frei." /
     "Die Box entlüftet zu langsam — ist das Loch frei? Die Messung läuft trotzdem weiter." /
     "Box-Check nicht gelungen — die Messung läuft mit Standardwerten weiter." followed by
     "Mund weg vom Mundstück." Attempt 1 starts ~1 s after the announcement once the box
     is quiet (at most 16 s).
2. **Attempts (up to 8), each:**
   - "Mund weg vom Mundstück und ruhig durchatmen. Beim Ton tief einatmen, so voll wie
     möglich, dann das Mundstück fest umschließen und so fest und lange wie möglich pusten."
     The box is zeroed meanwhile; keep the mouth off.
   - **Start tone** — only after the announcement has finished. Inhale off the mouthpiece as
     long as needed (the app waits up to 20 s), seal, blow.
   - While blowing: "Weiter pusten! Weiter!" every 1.5 s. The blow lasts as long as air
     comes — it ends when you breathe in through the mouthpiece or 1 s after the flow stops.
   - "Und jetzt sofort kräftig einatmen!" (only if you did not already start inhaling).
     The phone waits up to 20 s for the inhale. It ends on the pressure: once the suction is
     below 20 % of its peak (inhale stopped or mouth off) — no fixed time limit (30 s safety net).
   - "Mund weg vom Mundstück und ruhig weiteratmen." (5 s)
   - Spoken verdict "Versuch N akzeptabel." / "Versuch N verworfen: <reason>", auto-advance
     after 8 s, then "Kurze Pause — gleich geht es weiter." and the next attempt.
   - No blow within 20 s of the tone: "Da kam nichts an — noch einmal: beim Ton tief
     einatmen und dann fest pusten!" (twice), then the attempt is dropped.
3. **Closing:** "Messung beendet. Du kannst die Box jetzt öffnen."

### Interruptions and stops

- A call, going to the background or leaving the app ends the session as
  "Messung unterbrochen." (on screen only). An attempt in progress is saved.
- Blowing for 2 s during a pause stops the session ("Sitzung abgebrochen.").

## 4. Where the results are

Settings -> Developer -> **Messungen** lists sessions, newest first, with the box-check
state ("Belüftung frei", "Belüftung zu langsam", "Box-τ Standard", "Box undicht (alt)",
"kein Box-Check"). A session opens to the curves per attempt, one metrics row per attempt
("Box-τ 0,24 s" or "Box-τ 0,20 s (Standard)", plus the calibration id or "unkalibriert")
and "Box-τ: …, R²: …" of the box check.

**Export:** open a session, tap **"Exportieren"**. The zip holds `session.json`,
`boxcheck.csv`, `attempt-*.csv` and `attempt-*.meta.json`. Health data: share on purpose
only.

## 5. Values are "unkalibriert" until a factor is entered

Volume = factor × ∫pressure dt (+ a small vent term). Until a factor in L/(hPa·s) is set,
absolute litres are a placeholder. Stored curves are re-derived on view.

## 6. What to verify on the phone

Session flow (box closed, hands off the phone)
- [ ] Box check: the verdict is "Das Belüftungsloch ist frei." and the detail shows a
  Box-τ around 0.1–0.4 s.
- [ ] Each attempt: the start tone comes only after the announcement has finished; a blow
  before the tone does not start the measurement.
- [ ] A long blow (8 s and more) is not cut off; the curve ends where you breathed in.
- [ ] Stopping the blow without inhaling: "Und jetzt sofort kräftig einatmen!" follows ~1 s later.
- [ ] Taking the mouth off after the inhale does not start anything new.
- [ ] Prompts are not cut off mid-sentence.
- [ ] Background the app during an attempt: no crash, "Messung unterbrochen." on screen.

Results and export
- [ ] The result screen shows expiratory and inspiratory limbs per attempt.
- [ ] Messungen shows the session with the box-check label; old sessions still open.
- [ ] "Exportieren" produces the zip with all files.
- [ ] Set/unset the litre factor, reopen the detail: curves rescale.

Known limits: the volume scale is linear in pressure; a turbulent vent may need a
nonlinear calibration (Phase 4). Exported zips stay in `cacheDir` until the OS clears them.
