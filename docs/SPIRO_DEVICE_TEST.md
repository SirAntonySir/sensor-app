# Spirometry device test: hands-free guided measurement

Checklist for the first real-box session with the hands-free guided measurement
(branch `hands-free-measurement`, analysis version 6). The phone lies in a closed
lunchbox with a mouthpiece; nobody can touch it between the start tap and the closing
announcement. UI and prompt texts below are German and quoted verbatim from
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

1. Settings -> Developer -> **Liter-Faktor (L/hPa)**: optional. Enter a "Kennung" and a
   "Faktor (L/hPa)", then "Speichern". Without a factor every value is shown as
   "unkalibriert" (uncalibrated default, indicative only). The factor is read once when the
   guided screen opens; changing it mid-session has no effect. "Entfernen" clears it.
2. Settings -> Developer -> **Geführte Messung**. The preparation screen reads:
   "Aufrecht hinsetzen, das Mundstück fest mit den Lippen umschließen, Box schließen.
   Beim forcierten Manöver kann Schwindel auftreten."
3. Put the phone in the lunchbox, mouthpiece connected, lid closed.
4. Tap **"Los geht's"** (the only tap). Screen stays on, goes immersive and is pinned;
   from here on nothing may be touched. "Zurück" is only available before this tap.

## 3. What the person hears and does, in order

The phase announcements are spoken (TTS); tones and a haptic confirm accompany them.

1. **Start gesture.** "Gleichmäßig in das Mundstück atmen, bis der Balken voll ist — das
   startet die Messung." Breathe steadily into the mouthpiece until the bar is full
   (about 2 s of sustained overpressure).
2. **Box check.**
   - "Kurz die Luft anhalten — zwei Sekunden Nullabgleich." (zeroing, thin bar)
   - "Box-Check: gleichmäßig in das Mundstück pusten, bis der Balken voll ist."
   - "Stopp — Luft anhalten, Lippen am Mundstück lassen."
     (the hold ends 4.5 s after the pressure peak, at most 10 s after the hold starts; the
     pressure decay gives the leak time constant tau)
   - Verdict, one of: "Die Box ist dicht genug." / "Die Box verliert schnell Luft. Deckel
     und Mundstück prüfen. Die Messung läuft trotzdem weiter." / "Box-Check nicht gelungen
     — die Messung läuft ohne Leck-Korrektur weiter."
3. **Release step** (as built, not in the spec), spoken together with the verdict:
   "Kurz den Mund vom Mundstück nehmen, damit die Box Luft ablässt, dann das Mundstück
   wieder fest umschließen." Take the mouth off, let the box vent, seal the mouthpiece
   again. The step lasts at least 12 s (so the whole instruction is heard) and ends once pressure
   has settled near ambient (1 s), or after 16 s at the latest.
4. **Attempts (up to 8), each:**
   - "Einfach ruhig und normal durch das Mundstück weiteratmen." (3 tidal breaths; screen
     "Atemzug N von 3")
   - "Jetzt durch das Mundstück so tief einatmen, wie du kannst — ganz voll machen!"
   - "Jetzt so fest und schnell wie möglich in das Mundstück pusten — und weiterpusten, bis
     keine Luft mehr kommt!", with "Weiter pusten! Weiter!" every 1.5 s
   - "Und jetzt sofort kräftig und tief wieder einatmen!" (forced inhale)
   - "Sie können normal weiteratmen." (recovery, 5 s)
   - **Feedback, spoken:** "Versuch N akzeptabel." or "Versuch N verworfen: <reason>".
     It advances by itself after 8 s ("Weiter in N s"); the on-screen button
     "Überspringen" skips it, but nobody can reach it inside the box, so expect the 8 s.
   - "Kurze Pause — gleich geht es weiter." then the next attempt. If nothing arrived:
     "Da kam nichts an — noch einmal: tief einatmen und dann fest pusten!" and
     "Der Versuch konnte nicht ausgewertet werden. Bitte wiederholen."
   - After 8 attempts: "Maximal acht Versuche pro Sitzung erreicht — bitte für heute
     beenden."
5. **Closing:** "Messung beendet. Du kannst die Box jetzt öffnen." The screen is unpinned and
   shows "Sitzung abgeschlossen", the count of acceptable attempts, the best attempt and
   the flow-volume curves; "Fertig" returns.

### Interruptions and stops

- A call, going to the background or leaving the app ends the session as
  "Messung unterbrochen." (shown on screen only, never spoken). An attempt
  in progress is saved; there is no resume.
- "Sitzung abgebrochen." is the user-initiated stop.
- Both end on a "Fertig" screen with the message.

## 4. Where the results are

Settings -> Developer -> **Messungen** lists sessions, newest first: date/time,
"N Versuche, M akzeptabel" and the box-check state ("Box dicht", "Box undicht",
"ohne Leck-Korrektur", "kein Box-Check" for sessions recorded before the box check).
Empty list: "Noch keine Messungen". A session opens to the curves per attempt, one metrics
row per attempt ("Leck-korrigiert" or "ohne Leck-Korrektur", plus the calibration id or
"unkalibriert") and "Leck-τ: …, R²: …" of the box check.

**Export:** open a session, tap **"Exportieren"**, pick a target in the chooser
"Messung exportieren". The zip (`application/zip`) holds `session.json`, `boxcheck.csv`,
`attempt-*.csv` and `attempt-*.meta.json`. Health data: only share it on purpose, it is
stored raw on the device (`filesDir/spirometry/`) and the zip is built in `cacheDir`.

## 5. Values are "unkalibriert" until a factor is entered

Volumes use the uncalibrated default litre factor until the developer litre factor is set.
Curves and metrics are then labelled "unkalibriert"; treat absolute litres as indicative.
Leak correction (analysis v6) works independently of the litre factor. Stored curves are
re-derived on view, so setting or changing the factor re-labels and rescales old sessions.

## 6. What to verify on the phone

Settings and factor
- [ ] Save factor "test" / 0.05, leave and reopen: persisted. "abc", "0" and "-1" show
  "Faktor muss eine Zahl größer 0 sein" and keep the stored value; an empty Kennung shows
  "Kennung fehlt". A comma decimal ("0,05") is accepted. "Entfernen" clears it.

Session flow (box closed, hands off the phone)
- [ ] After "Los geht's" the first attempt starts without any touch: box check with zeroing,
  blow and hold bars, then the release instruction.
- [ ] After the release step (mouth off, then on again) attempt 1 starts normally; no
  leftover hold pressure at its start.
- [ ] Feedback is spoken, shows "Weiter in N s", and advances alone after 8 s; "Überspringen"
  advances immediately (check once before closing the box).
- [ ] Prompts are not cut off mid-sentence, in particular the box-check verdict plus
  release instruction and the "verworfen" reasons.
- [ ] After the closing announcement the screen is unpinned, the status bar is visible,
  "Fertig" and Back work.
- [ ] Background the app during the box check and during an attempt: no crash; returning
  shows "Messung unterbrochen." on screen (not spoken); an interrupted attempt appears in the session.
- [ ] A leaky box (lid ajar) yields "Die Box verliert schnell Luft. ..." and the session
  still completes; a tight box yields "Die Box ist dicht genug."

Results and export
- [ ] The result screen shows the curves; without a factor the caption says uncalibrated,
  with a factor the curve uses it.
- [ ] Messungen lists sessions newest first with correct counts and box-check text; an old
  session without box check shows "kein Box-Check" and no tau line.
- [ ] A session opens with curves, per-attempt metrics rows and "Leck-τ / R²" (or dashes).
- [ ] "Exportieren" opens the chooser "Messung exportieren"; the saved zip contains
  `session.json`, `boxcheck.csv`, `attempt-*.csv`, `attempt-*.meta.json` (zip creation is not
  unit-tested, so verify this here).
- [ ] Set/unset the litre factor, reopen the detail: curves update.

Known limits to keep in mind: exported zips stay in `cacheDir` until the OS clears them;
attempts without a derivable curve are omitted from the metrics rows; an interruption
during the box check leaves an empty stopped session in the list.
