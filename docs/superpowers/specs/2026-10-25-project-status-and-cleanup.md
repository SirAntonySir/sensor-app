# sensor-app — Status, cleanup and UX audit (2026-10-25)

*Snapshot of where the project stands, what to remove, and what the UX audit
found. Basis for the cleanup plan and for re-deciding product direction. The
UX audit is a code read, not a hands-on device test.*

## 1. Where we stand

### Repository state

| Item | State |
|---|---|
| Current branch | `quality-pass`, 8 commits ahead of `main` (ktlint, CI, calibration, rename to bluewinglabs) |
| `main` vs `origin/main` | 36 commits **not pushed** |
| `claude/festive-montalcini-c0d7e8` (worktree) | 4 **unmerged** spiro commits (flow-volume curve, v4 FVC zero-point rebase), still on `com.cloudhaus` packages → conflicts with the rename |
| `worktree-spirometry-phase2` (worktree) | fully merged, still on `cloudhaus` packages |
| `prebaked-exercise-icons` | fully merged |
| `.claude/worktrees/` | 883 MB on disk |

### What exists

**Training ("Üben")** — Android + iOS, one shared Compose renderer.

- Dashboard → unit detail → exercise (instructions → calibration → countdown → active → complete).
- 6 `ExerciseType`s: Candle, Windmill (Pinwheel art), Dandelion, FloatBall have real
  procedural animations; CountingBreaths ("MIE") and TimedBreaths ("4-7-11" etc.)
  are text/timer displays.
- Start-of-session exhale calibration (in memory only), drift-tracking baseline,
  prebaked exercise icons, mock sensor for emulators.
- Progress (completions, medals, unlocks) is in memory only and lost on restart.

**Measurement ("Messen", spirometry)** — Android only, DEBUG only (Settings → Developer).

- Capture / store / analysis layers (FVC, FEV1, PEF, FEF25-75, FET, BEV, quality checks) — well tested.
- Guided session flow (Phase 2): attempt machine, session conductor, TTS/haptic
  prompts, foreground service, screen pinning.
- Spirometry lab and sensor-debug screens.
- Litres use the uncalibrated `DEFAULT_K_L_PER_HPA`.

**Infrastructure** — ktlint with baselines (shared 466, androidApp 74 entries),
GitHub Actions CI (ktlint, shared tests, Android + iOS builds), XcodeGen.

**Planned, not built** — roadmap subsystems A–E
(`2026-09-29-unified-app-roadmap.md`): A data backbone (plan written, no code),
B animations as measurement feedback, C spirometry UX/edge cases, D sensor
calibration, E unified "Üben/Messen" home. Spirometry Phase 3 (results &
trends) is specified but not built.

### Related projects on disk

| Project | What | Verdict |
|---|---|---|
| `~/Dev/Projects/Animation composer` (GitHub `SirAntonySir/animation-composer`, pushed, 306 MB, <1 MB real content) | Vite/TS workbench + partial translator (emits skeleton, Canvas body left as TODO + AI prompt) that turned the Claude Design `source.jsx` files into the 4 animations. Validation harness and `make promote` were never built. Untouched since 2026-05-08. | All 4 animations were promoted and **have since been tuned further in sensor-app** — the composer copies are stale (old package `com.cloudhaus`, old sizes/palettes). Re-promoting would undo tuning. |
| `~/Downloads/Air Blow Anim*.zip` | Older pre-workbench Kotlin export (AnimationHost/DrawList engine, dandelion rig) | Superseded by the current per-composable design. |
| `~/Dev/Projects/barometer_app` | Flutter barometer recorder (20 Hz, JSON export) | Predecessor tool; not reviewed here. |

**Recommendation:** pull the source material (`animations/*/source.jsx`,
`meta.json`, the directive vocabulary from `design.md`, the dandelion AI port
prompt) into `docs/animation-sources/<name>/`, link it from
`docs/ANIMATIONS.md`, state that the sensor-app `.kt` files are the source of
truth, then archive the GitHub repo and delete the local folder. Keep the
workbench separate only if new Claude Design animations are coming soon.

## 2. Cleanup candidates

### Git and disk

- Decide on `claude/festive-montalcini-c0d7e8`: port the 4 flow-volume commits onto the renamed packages, or drop them.
- Remove worktree `spirometry-phase2` + branch `worktree-spirometry-phase2`; delete branch `prebaked-exercise-icons`.
- Push `main` (36 commits) after merging `quality-pass`.
- `.gitignore`: add `.obsidian/`, `.kotlin/`, `.DS_Store`.
- `iosApp/SensorApp.xcodeproj/project.pbxproj` is XcodeGen output but tracked — decide whether to keep tracking it (CI convenience) or ignore it.

### Dead code (verified by grep)

- `shared/.../model/Exercise.kt`: `Exercise`, `LocalizedText`, `ExerciseStep`, `Unit`, `Progression`, `ExerciseResult` are unused outside the file (only `ExerciseType`, `StepConfig` are used).
- `shared/.../ui/common/PressureIndicator.kt`: unused.
- `NoRigPlaceholder` in `BreathRig.kt`: unreachable.
- Stale KDoc `sensor/SensorSourceProvider.kt:9` ("iOS not yet wired").
- Unused build config in `shared/build.gradle.kts`: `koin-core`, `koin-android` (Koin is only used in androidApp), `compose.components.resources` + `packageOfResClass` (no `composeResources` folder exists) → also drop the iOS "Copy Compose Resources" post-build script in `iosApp/project.yml` and the CLAUDE.md section — *unless* we adopt shared Compose resources for strings (see §3, F4).

### Duplicated platform logic → move to `:shared`

- Exercise catalog `ExerciseUnit.allUnits` + medal logic (Kotlin and Swift copies).
- Progression/unlock logic — already diverged (Android recomputes from completion minimums; iOS flips `isUnlocked`; keys are `Int` vs `String`).
- Name → `ExerciseType`/config parsing, `isBlowExercise`, descriptions, icons (Android even has `exerciseIcon` twice).
- iOS `SharedExerciseEngine` re-implements the sensor → detector → engine wiring that Android builds inline in a composable.

### Docs

| File | Action |
|---|---|
| `docs/IMPLEMENTATION_PLAN.md` | archive (aspirational versions, never-done module split, Supabase) |
| `docs/REFERENCE_BREATHINGAPP.md` | delete (points at a deleted local folder, recommends Supabase) |
| `docs/SPIROMETRY_PHASE1_CHANGES.md` | archive |
| plans: spirometry phase 1 + 2 | archive (implemented) |
| specs: 2026-07-01 barometer + settings-logging, prebaked icons | archive (done) |
| `ANIMATIONS.md`, `SPIRO_BOX_EXPERIMENTS.md`, roadmap, data backbone spec + plan, phase 2/3 designs, spec PDF, curriculum brainstorming | keep (fix curriculum item D-04 re Supabase) |

Archive = move to `docs/archive/`.

### Tooling

- Makefile: add `bake-icons`; align `make test` with CI (`testDebugUnitTest desktopTest iosSimulatorArm64Test`).
- Tests missing for `CountingBreathsEngine`, `TimedBreathsEngine`, `ExerciseEngineFactory`, `model/`, platform sensor sources.

## 3. UX audit (Nielsen, Shneiderman, anti-patterns)

Severity on Nielsen's 0–4 scale. Paths: A = `androidApp/src/androidMain/kotlin/com/bluewinglabs/sensorapp/`, S = `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/`, I = `iosApp/iosApp/`.

### Nielsen's 10 heuristics

| # | Heuristic | Finding | Sev |
|---|---|---|---|
| 1 | Visibility of system status | No live readout of the real breath during an exercise; only the animation. Android never says it is on the mock sensor (iOS shows a badge). "Keine Sensordaten — Box und App prüfen." names no concrete step. | 3 |
| 2 | Match with the real world | FVC/FEV1/PEF/FET shown raw to patients, with uncalibrated litres that look exact. Internal codes as names ("MIE", "FloatBall"). German prompts mix "du" and "Sie". | 3 |
| 3 | User control & freedom | **Guided measurement has no visible cancel**, with screen pinning + hidden system bars — a modal trap for a dizzy patient (A `ui/spirometry/GuidedMeasurementScreen.kt:72-74`). Session abort during pause is an undocumented blow gesture. Exercises have no cancel in countdown/active; on iOS leaving doesn't stop engine/sensor/countdown (I `Views/ExerciseView.swift:61-64, 363`). | **4** |
| 4 | Consistency & standards | Game in English, measurement in German, side by side in Settings. iOS: no spirometry, no results on the completion card, different unlock logic. | 3 |
| 5 | Error prevention | Locked units are only dimmed, still tappable (A `ui/dashboard/DashboardScreen.kt:113-114`). Debug intensity slider / Blow button ship to all users — an exercise can be "completed" without breathing (A `ui/exercise/ExerciseScreen.kt:155-160`). "Clear log" and session delete without confirmation. | 3 |
| 6 | Recognition over recall | "x / 5 completions" and medal thresholds never explained. | 2 |
| 7 | Flexibility & efficiency | Calibration re-asked on every app start (in memory). | 1 |
| 8 | Aesthetic & minimalist | Six "fill the bar" phases in the guided flow ("Pusten, bis der Balken voll ist — und weiter!") — the stress pattern the roadmap itself names as root cause. Metrics as raw text lines. | 3 |
| 9 | Recognize/diagnose/recover | "Versuch verworfen" can appear **without any reason**: `?.ifEmpty { emptyList() }` is a no-op, so an empty issue list stays empty (S `spirometry/guided/GuidedSessionConductor.kt:136-138`). No escalation after repeated "no blow detected". | 3 |
| 10 | Help & documentation | No onboarding, no help, no explanation of box/mouthpiece outside the preparation text. | 2 |

### Shneiderman's 8 golden rules

| Rule | Finding |
|---|---|
| Strive for consistency | see Nielsen 4 |
| Universal usability | No semantics/contentDescription on animation Canvases; no reduced-motion (dashboard windmill spins permanently); color-only phase coding; fixed `sp` sizes (e.g. `120.sp`); primary teal `#27A1A3` on white ≈ 3.1:1 (below AA 4.5:1); no dark theme. **Sev 3** |
| Informative feedback | see Nielsen 1 |
| Dialogs that yield closure | Session-complete shows only "n acceptable attempts", no interpretation; progress lost on restart. |
| Prevent errors | see Nielsen 5 |
| Permit easy reversal | Nothing is undoable (clear, delete, recalibrate). |
| Internal locus of control | Guided phases advance on signal only; user can't step forward/back. |
| Reduce short-term memory load | see Nielsen 6 |

### Anti-patterns

- **Hidden core feature:** spirometry is DEBUG-only under Settings → Developer.
- **Debug UI in release:** virtual intensity slider/blow button.
- **No localization infrastructure:** no `strings.xml` / `Localizable.strings`; all strings inline, duplicated per platform.
- **Magic numbers in UI copy:** "5 completions" hard-coded in 3+ places per platform; "Maximal acht Versuche" as literal text.
- **Silent blank screen:** `UnitDetailScreen` renders nothing when the unit isn't found (`?: return`).
- **Business logic in the UI layer:** `ExerciseScreen` builds sensor/detector/engine and parses names; `GuidedMeasurementScreen` owns sensor lifecycle, stall timer, kiosk mode and service; `liveLine` is a non-observable `ArrayDeque` in `remember`; settings read once instead of observed.
- **Two halves:** game and measurement don't share store, language, or feedback style (the roadmap's own diagnosis).

### Prioritized fixes

| # | Fix | Effort |
|---|---|---|
| F1 | Always-visible "Abbrechen" in every guided phase; make screen pinning optional | S |
| F2 | Gate intensity slider / Blow button behind DEBUG on both platforms | XS |
| F3 | Enforce unit locks in navigation | XS |
| F4 | One UI language (German) and one form of address; move strings to resources | M |
| F5 | Never reject without a reason + next step; fix the `ifEmpty` no-op | XS |
| F6 | Plain-language measurement result; raw metrics in an expert view marked "unkalibriert" | M |
| F7 | Replace stress bars with animation feedback (roadmap B) | L |
| F8 | Persist progress + calibration (roadmap A); confirm/undo for destructive actions | M–L |
| F9 | Accessibility pass (semantics, reduced motion, labels beside colors, scalable type, AA contrast, dark mode) | M |
| F10 | Exercise catalog, name parsing, progression into `:shared`; fix iOS `onDisappear` cleanup | M |

## 4. Proposed order of work

1. **Hygiene (no behavior change):** branches/worktrees, `.gitignore`, dead code, unused deps, docs archive, Animation composer sources into `docs/animation-sources/`, Makefile. Push.
2. **Quick UX safety fixes:** F1, F2, F3, F5.
3. **Shared core:** F10 (catalog/progression into `:shared`) — prerequisite for consistent iOS/Android and for F4.
4. **Direction decision** (open, see §5), then roadmap A → B+C → D → E, folding in F4, F6–F9.

## 5. Open direction questions

To settle with Anton before planning step 4:

- Who is the primary user — patients at home, therapists, or Anton's own experiments with the box?
- Is spirometry a product feature or a research instrument (shipping vs. DEBUG lab)?
- Does iOS need parity, or is Android the lead platform?
- German only, or multilingual?
- What becomes of the Animation composer — archive, or keep for new animations?
- What happens to the festive-montalcini flow-volume work?
