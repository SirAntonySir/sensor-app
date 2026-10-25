# Animation sources

These are the original Claude Design sources for the four shipped exercise animations,
copied from the archived Animation composer workbench
(github.com/SirAntonySir/animation-composer).

| Folder | Kotlin port |
|---|---|
| `candle/` | `shared/.../ui/animation/candle/Candle.kt` |
| `dandelion/` | `shared/.../ui/animation/dandelion/Dandelion.kt` |
| `floatball/` | `shared/.../ui/animation/floatball/FloatBall.kt` |
| `pinwheel/` | `shared/.../ui/animation/pinwheel/Pinwheel.kt` (Windmill exercise) |

Each folder holds `source.jsx` (annotated SVG/JSX from Claude Design) and `meta.json`
(state binding, default size, palette, tuning knobs). `dandelion/ai-port-prompt.md` is
the prompt the workbench used to have an AI fill in the Canvas drawing code.
`VOCABULARY.md` documents the `data-*` directive format used in the sources.

**The `.kt` files in `shared/src/commonMain/kotlin/com/bluewinglabs/sensorapp/ui/animation/`
are the source of truth.** They have been tuned beyond these sources (sizes, palettes,
behaviour), so do not regenerate them from here. Package names in the sources may say
`com.cloudhaus` (historical; the project is now `com.bluewinglabs`).
