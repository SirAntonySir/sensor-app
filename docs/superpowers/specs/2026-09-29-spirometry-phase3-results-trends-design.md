# Spirometry Phase 3 — Results & Trends UI — Design

*Approved in brainstorming 2026-09-29. Implements spec §6 (Grafische
Darstellung) and the §9 display rules of
`docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf`.
Builds on Phase 1 (store/analysis) and Phase 2 (guided flow,
`docs/superpowers/specs/2026-09-29-spirometry-phase2-guided-flow-design.md`).*

## Decisions taken during brainstorming

- **Scope: all three §6 levels** — Einzelmessung (flow-volume loop +
  volume-time curve), Sitzung (session view with spread), Verlauf (Trend
  weeks–months + Langzeit months–years). Trend charts will render sparse
  until data accumulates; they ship ready.
- **Entry: a single "Spirometrie" hub** under Settings → Developer,
  consolidating the existing lab and guided entries. Navigation is shaped
  like the final standalone mode (§1); promoting it to the dashboard later
  is moving one entry. Not user-facing yet.
- **Architecture: shared Canvas charts + shared results repository,
  Android hub shell.** No chart library — hand-drawn procedural `Canvas`
  composables in commonMain, the repo's animation convention. iOS-ready
  for Phase 4.
- **Live P5 upgrade included:** the guided flow's forced-exhale view
  becomes a live-building flow-volume loop (§6), frozen on the feedback
  card with overlays.

## Non-goals

- No interpretation, zones, or diagnostic hints anywhere (§9 — prototype
  shows curves and raw values only). Percent-of-baseline display waits for
  a defined baseline concept (Phase 4+).
- No calibration/person data/BTPS (§8/§2, Phase 4). Liter values stay
  labeled "unkalibriert"; PEF stays "orientierend".
- No dashboard/user-facing entry yet.
- No Supabase/sync — health data stays local (§9, DSGVO Art. 9).
- No iOS screens (charts are commonMain and iOS-ready; the Swift shell is
  Phase 4).

## 1. Data layer — `SpiroResultsRepository`

Shared class in `shared/src/commonMain/.../spirometry/results/` between the
store and the UI:

- **Loading:** wraps `SpirometrySessionStore` — lists sessions, loads a
  session's attempts, runs `SignalProcessing.toSeries` +
  `ManoeuvreAnalyzer.analyze` (passing the exhale-window hint when
  `AttemptMeta` carries one) + `QualityChecker`, yielding an
  `AttemptResultView(series, metrics, quality, meta)` per attempt.
  Attempts without a detected exhale window follow the Phase 2 rule: not
  analyzed, shown as "nicht auswertbar".
- **Version-keyed cache:** computed metrics memoized in memory and
  persisted as `attempt-N.metrics.v<SPIRO_ANALYSIS_VERSION>.json` beside
  the raw CSV. An analysis-version bump (e.g. the pending FVC rebase)
  invalidates every cache file implicitly — raw CSVs remain the only
  source of truth (§7); the cache is additive and disposable.
- **Session summaries** (for list + trend levels): best attempt (same
  `fvcL + fev1L` rule as `SessionEvaluator`), best FVC/FEV1/PEF,
  acceptable count, spread (min–max FVC of acceptable attempts), and the
  §6 Messbedingungen fields from `AttemptMeta` (device model, app version,
  analysis version, calibration factor).
- **Personal best:** best attempt across all sessions by the same rule —
  computed on demand, never stored.

Pure Kotlin, no platform imports; tested in commonTest against a fake
`SpiroFileIo` with synthetic manoeuvres.

## 2. Chart composables

Shared composables in `shared/src/commonMain/.../ui/spiroviz/`, geometry
split into pure functions (`ChartGeometry.kt`) so coordinate math is
unit-testable without rendering. Hand-drawn `Canvas`, `kotlin.math` only.

- **`FlowVolumeLoop`** — flow (L/s) over volume (L), §6 Hauptdarstellung.
  Up to three overlaid curves: current attempt bold, previous attempt
  pale, personal best dashed ("direktes Übereinanderlegen" makes shape
  changes visible when numbers look similar). "Previous" = the
  chronologically previous analyzable attempt in the same session, else
  the previous session's best attempt; overlays that don't exist yet are
  simply omitted. Simple axes with tick labels; no zones.
- **`VolumeTimeChart`** — volume over time with the §6-required FEV1
  marker (point + label at `timeZero + 1 s`) and a subtle marker at the
  back-extrapolated `timeZero` (makes BEV visually explicable).
- **`TrendChart`** — one composable, two modes.
  - *Trend* (weeks–months): one dot per session (best value), a thin
    vertical spread bar per session (§6: rising spread at stable best is
    the early warning), rolling-mean line smoothing the daily swing
    (window: 5 sessions, a named tuning constant).
  - *Langzeit* (months–years): monthly best values.
  - Both modes: the §6 reference-decline line (−25–30 ml/year FEV1,
    anchored at the first session's best) and small condition markers
    wherever device / calibration / analysis version changed vs. the
    previous session (§6 "Messbedingungen mitführen").
  - Sparse data: fewer than 3 sessions → dots plus a plain hint, no
    rolling mean.

## 3. Hub & navigation

- **`SpirometryHubScreen`** (androidApp `ui/spirometry/`): "Geführte
  Messung starten", "Sitzungen", "Verlauf", and a diagnostics row (opens
  the existing lab screen; hosts the `PromptPolicy` switch). Settings →
  Developer shrinks to one "Spirometrie" entry opening the hub; the two
  existing entries and the settings-level policy switch fold into it.
- **Routes:** `spiroHub` → `spiroSessions` (newest first; per-session
  one-liner: date, attempt count, best FVC/FEV1, acceptability) →
  `spiroSession/{id}` (§6 Sitzung level: per-attempt rows with
  acceptability badges and values, best highlighted, spread visible;
  share-CSV per attempt; **session delete with confirmation** — DSGVO
  deletion hygiene) → `spiroAttempt/{id}/{n}` (loop + volume-time curve,
  metrics, quality verdict). `spiroTrend` hosts `TrendChart` with a
  Trend/Langzeit toggle.
- **§9 framing:** persistent footer "Nicht für diagnostische Zwecke
  bestimmt." on hub and results screens; "unkalibriert" on liter values;
  "orientierend" on PEF. All-German UI.

## 4. Live P5 loop upgrade

- During ForcedExhale the guided screen builds a live series from
  `(p − zeroBaseline) · DEFAULT_K_L_PER_HPA` with finite-difference flow
  and renders it via the same `FlowVolumeLoop` composable (§6: live
  buildup, freezes after). The frozen loop appears on the P7 feedback card
  with previous/best overlays.
- Live math is display-only — official numbers come exclusively from the
  offline analyzer (§7 layering untouched).
- Small additive machine change: `GuidedAttemptMachine` exposes its
  zeroing baseline read-only (`val zeroBaselineHpaOrNull`) so the screen
  can compute live overpressure.

## 5. Testing

- **commonTest, geometry:** axis normalization, polyline mapping, FEV1
  marker position, decline-line slope, rolling mean, spread computation,
  condition-marker detection, sparse-data branching.
- **commonTest, repository:** fake-IO tests — cache write/read, cache
  invalidation on analysis-version bump, personal best across sessions,
  summary derivation, unanalyzable-attempt handling.
- **Screens:** thin, compile-gated, manual pass (Phase 2 pattern).

## Dependencies & open items

- The pending FVC-rebase decision (Phase 2 follow-up) changes displayed
  volumes when it lands; the version-keyed cache absorbs it by design.
- Trend/Langzeit views need accumulated real sessions to be meaningful —
  box sessions start filling them immediately.
