# Port `Dandelion` procedural drawing from JSX to Compose

## What you're doing

The static translator already generated the `Dandelion` Kotlin file with
correct package, palette, config, composable signature, frame loop,
`LaunchedEffect(endTrigger)`, and `Seed` particle class. What's missing is the
procedural drawing — the `Canvas { ... }` body is currently a TODO.

Your task: read the JSX drawing helpers, port them to Compose `DrawScope` extension
functions at the bottom of `Dandelion.kt`, and replace the TODO in the
`Canvas { ... }` body with calls into them.

## Files

**Source — the JS canvas drawing to port:**
`animations/dandelion/source.jsx`

Functions to port (these are the names extracted from the JSX top level):
- `drawScene`
- `drawStemAndLeaves`
- `drawLeaf`
- `drawSeedHead`
- `drawSeed`
- `hexA`

Plus any inline drawing inside the React component's `tick()` if present.

**File to edit:**
`animations/dandelion/Dandelion.kt`

**Style exemplar (a complete working port of this same animation):**
`../sensor-app/shared/src/commonMain/kotlin/com/cloudhaus/sensorapp/ui/animation/dandelion/Dandelion.kt`

Match its style and API choices exactly. This is the target idiom.

## Translation rules

| JS canvas | Compose DrawScope |
|---|---|
| `ctx.beginPath() / moveTo / lineTo / bezierCurveTo / quadraticCurveTo / closePath` | `Path().apply { moveTo(...); cubicTo(...); quadraticBezierTo(...); close() }` |
| `ctx.fill()` after a path | `drawPath(path, color = ...)` or `drawPath(path, brush = ...)` |
| `ctx.stroke()` after a path | `drawPath(path, color = ..., style = Stroke(width = ..., cap = StrokeCap.Round))` |
| `ctx.fillStyle = "#RRGGBB"` | pass `color = Color(0xFFRRGGBB)` to the next draw call |
| `ctx.fillStyle = c.stem` (palette ref) | use the matching field of the `palette` parameter |
| `ctx.createLinearGradient(...)` + `addColorStop` | `Brush.linearGradient(colorStops = arrayOf(0f to ..., 1f to ...), start = Offset(...), end = Offset(...))` |
| `ctx.createRadialGradient(...)` | `Brush.radialGradient(colorStops = ..., center = Offset(...), radius = ...)` |
| `ctx.save() / translate / rotate / scale / restore()` | `withTransform({ translate(...); rotate(...); scale(...) }) { ... }` |
| `ctx.ellipse(cx, cy, rx, ry, ...)` | `drawOval(brush_or_color, topLeft = Offset(cx-rx, cy-ry), size = Size(rx*2, ry*2))` |
| `ctx.arc(cx, cy, r, 0, TAU)` | `drawCircle(color, radius = r, center = Offset(cx, cy))` |
| `ctx.globalAlpha = a` then draw | use `alpha = a` parameter on the draw call, or wrap in `withTransform` and apply per-call |
| `hexA(hex, a)` JS helper | `Color(0xFFrrggbb).copy(alpha = a)` |
| `Math.sin / cos / pow / PI / random()` | `kotlin.math.sin / cos / pow / PI`, `Random.nextFloat()` |

## Hard constraints (sensor-app conventions — non-negotiable)

1. **iOS-safe APIs only.** `kotlin.math.*` and `kotlin.random.Random` — never `java.lang.Math` or `java.util.Random`. The wasm build will fail loudly on JVM-only APIs.
2. **No Compose-state writes from inside the `Canvas { ... }` block.** That block runs in the draw phase. Plain class field mutations are fine. Move `MutableState` writes into the `withFrameNanos` block (already done in the scaffold).
3. **Keep the existing scaffold intact:** palette + config + composable signatures, the `withFrameNanos` loop, the `LaunchedEffect(endTrigger)` with the staggered concurrent-`launch` release pattern, the `Seed` class. Don't rename or restructure these.
4. **Particle physics already handled** by `Seed.update(...)` in the scaffold. If the JSX has details the scaffold's `Seed` doesn't capture (e.g. wind, head position parameters), expand the `Seed.update(...)` signature to match the JSX.
5. **Drawing helpers as private extensions:** structure new code as `private fun DrawScope.drawScene(...)`, `private fun DrawScope.drawStemAndLeaves(...)`, etc. — not free functions, not class methods.
6. **Imports** to add (typical): `androidx.compose.ui.geometry.{Offset, Size}`, `androidx.compose.ui.graphics.{Brush, Path, StrokeCap}`, `androidx.compose.ui.graphics.drawscope.{DrawScope, Stroke, withTransform}`.

## Verification (you must run these before reporting done)

From the project root:

```bash
./gradlew :workbench-runtime:compileKotlinWasmJs
```

Must succeed. Iterate on errors until it does.

Then rebuild the bundle the workbench loads:

```bash
./gradlew :workbench-runtime:wasmJsBrowserDevelopmentExecutableDistribution
```

After that succeeds, tell the user to refresh http://localhost:5173/ — the middle
"Compose preview" pane should render the same animation as the left "JSX preview"
pane, driven by the same breath simulator.

## Report back with

- Which JS functions you ported and which Compose helpers they became.
- Any places the JSX did something the Compose port couldn't reproduce exactly (and why).
- Any expansions you made to `Seed` / the `buildDandelionParticles` helper to support data the scaffold didn't capture.
- The final compile result.
