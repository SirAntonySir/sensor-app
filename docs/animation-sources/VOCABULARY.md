# Directive vocabulary (source format)

*Extracted from `design.md` of the archived Animation composer workbench
(github.com/SirAntonySir/animation-composer). Historical reference for reading the
`source.jsx` files next to this file; nothing in sensor-app parses this format.*

The JSX/SVG that Claude generates is **annotated SVG with a finite vocabulary of `data-*` attributes and a few custom elements** (`<emitter>`, `<state-machine>`, `<palette>`, `<config>`, `<procedural>`). Both the JS preview renderer and the translator implement the same vocabulary.

## Root binding

```html
<svg viewBox="0 0 200 300"
     data-anim-name="Candle"
     data-state="Candle"
     data-breath-from="pressure"
     data-end-trigger-from="isBlownOut">
  ...
</svg>
```

Tells the translator: composable name, `AnimationState` subclass, which field maps to `breath`, which discrete field bumps `endTrigger` (wired via `LaunchedEffect(state.<field>)` in the generated `BreathRigView` branch).

For multi-field states (e.g. Sailboat with `progress`, `blowCount`, `targetCount`):

```html
<state-var name="progress" from="state.progress" type="Float" />
<state-var name="blowCount" from="state.blowCount" type="Int" />
```

## Reactive bindings (continuous)

Expression context: `breath` (0..100), `breathN` (0..1), `time` (s), `dt`, `sin`, `cos`, `pow`, `sqrt`, `lerp`, `clamp`, `noise(t)`, `rand(min,max)`.

```html
<g data-bind-rotate="sin(time * 2) * (1.5 + breathN * 4)"
   data-pivot="100,200">
  <path d="..." fill="#7BA86B" />
</g>

<path d="M..." data-bind-opacity="1 - breathN * 0.6" />

<circle cx="100" cy="100" r="10"
        data-bind-attr-r="10 + breathN * 5"
        data-bind-attr-fill="breathN > 0.7 ? palette.flameCool : palette.flameHot" />
```

Targets: `rotate`, `translate-x`, `translate-y`, `scale[-x|-y]`, `opacity`, `attr-<name>` (any SVG attribute).

Translator output: each binding becomes an expression evaluated in the Compose `Canvas` block, wrapped in `withTransform { ... }` for transforms.

## Particle emitters

```html
<emitter id="seeds"
         anchor="#dandelion-head"
         emit-on="endTrigger"
         count="99"
         stagger-ms="i * 8"
         particle-life="3.5s">
  <template>
    <circle r="6" fill="palette.seedFluff" />
  </template>
  <init>
    <position expr="anchor.center + ring(i, [0,8,15,22,28,34])" />
    <velocity x="rand(-50,50) + breathN * 100"
              y="-100 - breathN * 200" />
  </init>
  <step>
    <gravity y="50" />
    <drag value="0.1" />
  </step>
</emitter>
```

Translator output: a `private class <Id>` with `var x, y, vx, vy; fun update(dt, ...)`, a `remember { buildList { ... } }`, plus the `coroutineScope { ... launch { delay(i*8L); ... } }` release pattern.

## State machines

```html
<state-machine id="flame">
  <state name="lit" initial="true" />
  <state name="out" />
  <transition from="lit" to="out" on="endTrigger" />
  <transition from="out" to="lit" after="4s" />
</state-machine>

<g data-show-when="flame == 'lit'">
  <!-- flame paths -->
</g>
```

Translator output: `var flame by remember { mutableStateOf("lit") }` + `LaunchedEffect(endTrigger) { ... }` + conditional drawing.

## Palette and config

```html
<palette name="CandlePalette">
  <color name="wax" value="#F5E6D3" />
  <color name="flameHot" value="#FFE066" />
  <color name="flameCool" value="#FF6B30" />
</palette>

<config name="CandleConfig">
  <knob name="flameWidth" type="Float" default="20" />
  <knob name="extinctionThreshold" type="Float" default="70" />
</config>
```

Translator output: matching `data class CandlePalette(...)` and `data class CandleConfig(...)` with `Default` companions, mirroring the Dandelion reference.

## Escape hatch — procedural draw blocks

For shapes the directive vocabulary can't express (Bezier-with-noise, custom shaders, complex composite drawing):

```html
<procedural id="stem" kt-fn="drawStem" inputs="breath, time">
  <preview-js><![CDATA[
    (ctx, { breath, time, w, h }) => {
      // 2D canvas drawing for the JS preview
    }
  ]]></preview-js>
</procedural>
```

Translator output: `private fun DrawScope.drawStem(breath: Float, time: Float) { TODO("implement procedural draw") }`. The `<preview-js>` body powers the JSX-side preview so the intended visual is on screen even while the Kotlin TODO is unfilled. **This is the explicit human-in-the-loop seam.**

