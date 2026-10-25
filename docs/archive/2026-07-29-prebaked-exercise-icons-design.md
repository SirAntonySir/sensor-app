# Prebaked Exercise Icons — Design Spec

**Date:** 2026-07-29
**Status:** Approved for planning

## Overview

Exercise icons across the app are currently generic Material icons (Android) and
SF Symbols (iOS) — e.g. FloatBall shows a speedometer, Windmill shows a "wind"
glyph. This spec replaces them, for the four exercises that have real
animations, with icons **rendered from the actual animation art**: the FloatBall
ball, the Windmill (Pinwheel) head, the Candle flame, the Dandelion seed head.

The icons are **prebaked**: each subject is rendered once to a PNG, committed as
a platform asset, and displayed as a plain image. The animation composables
remain the single source of truth; the PNGs are generated output. This keeps the
display side fully decoupled from the animation engine — Android loads a
drawable, iOS loads an asset-catalog image, and iOS needs **no** Compose
embedding for icons.

Non-animated exercises (Counting, Timed, MIE) keep their existing fallback icons.

## Goals

- Show the real animation subject as the icon for FloatBall, Windmill, Candle,
  Dandelion.
- Prebake to committed image assets; display code depends on assets, not on the
  engine.
- Keep it modular and regenerable: change the art → re-run one command → assets
  update. Adding/replacing an icon = add a composable + one registry entry +
  re-bake.

## Non-Goals

- No live/animated thumbnails. Icons are static single-frame posters.
- No new icons for Counting / Timed / MIE (no drawable subject exists). They keep
  their current Material icon / SF Symbol.
- No changes to the full-screen exercise animations themselves.
- No runtime rendering or on-device caching of icons.

## Surfaces changed

- **Android** `UnitDetailScreen` exercise-list rows (icon slot, bumped 28→32dp).
- **Android** `ExerciseScreen` pre-start "Get ready" screen (80dp icon).
- **iOS** `UnitDetailView` exercise rows (32pt slot).
- **iOS** `ExerciseView` pre-start `instructionsView` (80pt icon).

Dashboard does not show per-exercise icons and is untouched.

## Architecture

Five components, each with one job:

```
source composable  ──bake──▶  PNG asset  ──display──▶  Image
(commonMain)                  (per platform)           (Android / iOS)
        ▲
   single source of truth
```

### 1. Source icon composables — `commonMain` (single source of truth)

Add one **static** composable per animated exercise, co-located in that
exercise's existing animation file so it can reuse the file-private `DrawScope`
draw helpers. Each is a pure `Canvas` drawn once — no `withFrameNanos` loop, no
physics state, no `LaunchedEffect`. It draws **only the subject** (not the rig)
scaled with `withTransform` to fill its box with light padding:

| Exercise   | Composable      | Subject drawn                         | Reuses (private helper)              |
|------------|-----------------|---------------------------------------|--------------------------------------|
| FloatBall  | `FloatBallIcon` | the ball, resting                     | `drawBall(angle = 0)`                |
| Windmill   | `PinwheelIcon`  | the pinwheel head (fixed angle)       | `drawPinwheel(spinVel = 0)` (no motion-blur disc) |
| Candle     | `CandleIcon`    | a lit candle (body + wick + flame)    | `drawCandle` + `drawWick` + `drawFlame` |
| Dandelion  | `DandelionIcon` | the seed-head puffball                | `drawSeedHead`                       |

Notes:
- The subject is drawn bare on a **transparent** canvas (no background tile).
- Draw helpers use absolute design-space coordinates; the icon composable wraps
  them in a `withTransform` scale/translate so stroke widths scale proportionally
  and the subject is centered.
- These composables stay in the repo permanently. They are also reusable as live
  UI later if ever wanted, but this spec only bakes them.

### 2. Icon registry — `commonMain`

A single authoritative list ties exercise name → asset slug → source composable:

```kotlin
data class ExerciseIconSpec(
    val slug: String,               // e.g. "floatball"
    val exerciseNames: List<String>,// display names that use this icon, e.g. ["FloatBall"]
    val content: @Composable (Modifier) -> Unit,
)

val ExerciseIcons: List<ExerciseIconSpec> = listOf(
    ExerciseIconSpec("floatball",  listOf("FloatBall"), { FloatBallIcon(it) }),
    ExerciseIconSpec("windmill",   listOf("Windmill"),  { PinwheelIcon(it) }),
    ExerciseIconSpec("candle",     listOf("Candle"),    { CandleIcon(it) }),
    ExerciseIconSpec("dandelion",  listOf("Dandelion"), { DandelionIcon(it) }),
)

fun exerciseIconSlug(exerciseName: String): String? =
    ExerciseIcons.firstOrNull { exerciseName in it.exerciseNames }?.slug
```

- The **baker** iterates `ExerciseIcons` to know what to render and where.
- Platform display maps `exerciseIconSlug(name)` → its own resource; if `null`,
  fall back to the existing icon.
- Placed alongside `ExerciseAnimationRouter` in
  `shared/.../ui/animation/` (package `com.bluewinglabs.sensorapp.ui.animation`).

### 3. The baker — headless Compose Desktop render

- Add a `jvm("desktop")` target to `:shared`. The only `expect` in `commonMain`
  is `currentTimeMillis()`, so this needs exactly **one** new `actual`
  (`desktopMain`): `System.currentTimeMillis()`.
- Add a Gradle task `bakeExerciseIcons` (a `JavaExec` wired to the desktop
  compilation's runtime classpath, or `compose.desktop.application`) whose
  `main()`:
  1. For each `ExerciseIconSpec`, renders `content` inside an
     `ImageComposeScene(width = 512, height = 512, density = Density(1f))` with a
     transparent background.
  2. `scene.render()` → skia `Image` → `encodeToData(EncodedImageFormat.PNG)`.
  3. Writes the PNG into both platform asset locations (see §4).
- **Master size:** 512×512 transparent PNG per icon. 512 comfortably covers the
  largest display use (80pt @3x = 240px), so platforms only ever downscale.
- **No emulator/device required.**
- **Fallback mechanism:** if the desktop target proves troublesome to wire, use
  an on-device Compose `captureToImage()` instrumented test to produce the same
  PNGs. This changes only *how* bytes are produced, not the asset layout or
  display code. Falling back will be called out explicitly.

The desktop target ships nothing to the Android or iOS apps — it exists purely as
a build-time render tool.

### 4. Generated assets — committed, per platform

The bake task writes idiomatic per-platform assets (best display fidelity, no
shared-folder indirection):

- **Android:** `androidApp/src/androidMain/res/drawable-nodpi/ic_exercise_<slug>.png`
  (e.g. `ic_exercise_floatball.png`). `drawable-nodpi` keeps the 512px master
  density-independent; Compose scales it to the requested `dp`.
- **iOS:** `iosApp/iosApp/Assets.xcassets/Exercise<Slug>.imageset/` (e.g.
  `ExerciseFloatBall.imageset/`) as a single-scale imageset containing the 512px
  master, plus the generated `Contents.json`. Slug is PascalCased for the
  asset-catalog name.

Both the PNGs and the `Contents.json` files are committed.

### 5. Display integration

**Android** — replace the `Icon(exerciseIcon(name), …)` calls:
- `UnitDetailScreen.ExerciseRow`: if `exerciseIconSlug(name) != null` →
  `Image(painterResource(id = drawableFor(slug)), contentDescription = name,
  Modifier.size(32.dp))`, else the current `Icon(exerciseIcon(name))`.
- `ExerciseScreen.InstructionsContent`: same swap at `Modifier.size(80.dp)`.
- A small local `drawableFor(slug: String): Int` maps slug → `R.drawable.*`.

**iOS** — replace the `Image(systemName:)` calls:
- `UnitDetailView.ExerciseRow` (32pt frame) and `ExerciseView.instructionsView`
  (80pt): if the exercise has a baked icon → `Image("Exercise<Slug>")`
  `.resizable().scaledToFit()`, else the current SF Symbol.
- A small Swift helper mirrors slug lookup, or calls the shared
  `exerciseIconSlug(name)` via the framework. iOS uses **no** Compose for icons.

### Regeneration

Document in `docs/` (and a note in the iOS/Android build sections of
`CLAUDE.md`): to regenerate after changing animation art, run
`./gradlew bakeExerciseIcons`, then rebuild. The task overwrites the committed
PNGs and `Contents.json` in place.

## Testing / Verification

- **Registry test** (`commonTest`): `exerciseIconSlug` returns exactly the four
  animated names → their slugs, and `null` for Counting/Timed/MIE/unknown.
- **Bake smoke check:** `bakeExerciseIcons` produces four non-empty PNGs of the
  expected dimensions at the expected paths.
- **Visual verification:** build & install Android (`./gradlew
  :androidApp:installDebug`) and build the iOS target; confirm the four icons
  render correctly at both 32 and 80 sizes and that Counting/Timed/MIE still show
  their fallback icons.

Pure drawing has no meaningful branching logic, so there are no unit tests on the
icon composables themselves beyond the registry and bake checks.

## Risks & Mitigations

- **Desktop target wiring** (`compose.desktop`, skiko, compose-resources
  generation for a new target): the main structural change. Mitigation: the only
  `expect` needing an `actual` is `currentTimeMillis`; if wiring still fights us,
  fall back to on-device `captureToImage()` (§3) with no change to asset layout
  or display code.
- **commonMain deps on desktop:** engines/pipeline/sensor code in `commonMain`
  will now also compile for JVM desktop. It references no Android/iOS APIs (only
  the one `expect`), but Ktor/Supabase/Koin must resolve JVM artifacts. Verify
  during implementation; these libraries publish JVM targets.
- **Downscaling softness** at 32dp from a 512px master: acceptable; 512 is ample
  headroom. If any icon reads poorly, adjust the composable's internal padding
  rather than the master size.
- **Slug/name drift** between the shared registry and platform resource maps:
  minimized by keeping `exerciseIconSlug` as the single "which exercises have an
  icon" source; only the slug→resource binding is platform-local and trivial.

## Decisions (resolved)

- Static posters, not animated. ✔
- Subjects drawn bare (no background tile). ✔
- Master 512×512 transparent PNG. ✔
- Include Android pre-start 80dp icon (both platforms match). ✔
- Prebake to committed per-platform assets; display uses plain images. ✔
- Headless Compose Desktop baker (on-device capture as fallback). ✔
