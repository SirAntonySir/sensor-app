# Unified sensor-app — Roadmap (product vision)

*Brainstormed 2026-09-29 with Anton. The app currently has two disconnected
halves — the breathing-exercise "training game" and the spirometry
"measurement lab" (deliberately separated per the spirometry spec). This
roadmap unifies them into one coherent breathing app: exercises and
measurements are the same breath through the same sensor, differing only in
how strictly they are evaluated, and the procedural animations are the shared
visual language for both.*

## Guiding principles

- **One app, not two halves.** Exercise and measurement share the sensor
  pipeline, the data store, the animation system, and the history/trends view.
- **Animations are the shared language.** The same procedural Canvas
  animations that drive exercises can drive measurement feedback (blow out the
  candle / spin the pinwheel as hard as you can) — which is simultaneously the
  game's visual language AND the "continuous encouragement" the spirometry
  spec demands, without a stressful progress bar.
- **Every breath is data.** Exercises persist their raw trace + metrics like
  measurements do, so progress trends across both.
- **The medical acceptance logic exists so the numbers mean something**
  (spirometry spec §5), but strictness is a product decision, not a mandate —
  the product owner (Anton) tunes it. The spec is a template, not law.
- **No silent failure.** Every rejection names a concrete, friendly reason and
  a next step.
- **Local-only health data** (DSGVO Art. 9); shared Kotlin core, iOS-ready.

## Subsystems (build order)

| # | Subsystem | What it unifies | Status |
|---|---|---|---|
| **A** | **Shared data backbone** | One capture+store foundation; exercises persist raw trace + metrics too. | Spec written (this round) |
| **B** | **Animations as shared feedback** | Same animations drive exercise AND measurement; the spirometry forced-exhale becomes an animation (candle/pinwheel), retiring the stressful bar. | Planned |
| **C** | **Spirometry UX + edge cases** | On A+B: "abgesetzt" (blow interrupted) vs. box-leak vs. mouthpiece-leak, every rejection with a concrete friendly reason. | Planned |
| **D** | **Sensor calibration** | One calibration for both (k-factor + zero point); makes litres real. | Planned (was Phase 4) |
| **E** | **Unified UX/UI** | One home with "Üben" and "Messen" as two modes of one app; shared history/trends; retire the hidden developer labs. | Planned |

A is the foundation — nothing unifies without a shared store. B+C together
resolve the current field pain (the stressful measurement) using the animation
language. D and E build on top.

## Field context that motivated this (2026-09-29)

Anton's first real box sessions surfaced that the guided spirometry flow felt
stressful and kept rejecting attempts. Root causes were fixed incrementally
(scale-free live detection, window-end = manoeuvre end, leak-check suspension,
early-blow rerouting, step retries, clearer prompts, per-phase bars). The
deeper lesson: a 6-second "fill the bar" P5 was an invention that contradicted
the spec's model (continuous audible encouragement + live curve) and created
the stress. B+C will realign it around the animation language. This roadmap
captures the holistic response rather than continuing to patch.

## Related specs

- Spirometry base spec: `docs/superpowers/specs/2026-09-16-spirometrie-modus-spezifikation.pdf`
- Phase 2 guided flow: `docs/superpowers/specs/2026-09-29-spirometry-phase2-guided-flow-design.md`
- Phase 3 results/trends: `docs/superpowers/specs/2026-09-29-spirometry-phase3-results-trends-design.md`
- **Subsystem A (this round): `docs/superpowers/specs/2026-09-29-unified-data-backbone-design.md`**
- Open experiments: `docs/SPIRO_BOX_EXPERIMENTS.md`
