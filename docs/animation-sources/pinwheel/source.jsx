/**
 * Procedural Pinwheel Animation
 *
 * Same input contract as the dandelion:
 *   - breath: 0–100 → drives spin speed, lean, sway
 *   - endTrigger: increment to fire a "burst" spin (gust release)
 *
 * Visual model:
 *   - A wooden stick stem (slightly bent + swaying) with leaves at base,
 *     same scene as Dandelion Breath (sky/sun/horizon/grass omitted: the
 *     stage is transparent, like the dandelion file).
 *   - At the head, a pinwheel: hub + N triangular vanes radiating out.
 *     Vanes have a fold crease (light/shadow halves) so spinning reads.
 *   - Spin speed is proportional to breath (with momentum/inertia).
 *   - Wind gust on endTrigger spikes angular velocity then decays.
 */

const TAU = Math.PI * 2;

const Pinwheel = ({
  breath = 0,           // 0–100
  endTrigger = 0,       // increment to fire "gust"
  width = 600,
  height = 720,
  palette,
  windStrength = 0.4,
  showAxis = false,
}) => {
  const canvasRef = React.useRef(null);
  const stateRef = React.useRef({
    lastT: performance.now() / 1000,
    lastEndTrigger: 0,
    rafId: 0,
    swayPhase: Math.random() * TAU,
    breath: 0,
    burstFlash: 0,
    spinAngle: 0,        // current pinwheel rotation (radians)
    spinVel: 0,          // current angular velocity (rad/s)
    gust: 0,             // decaying gust impulse from endTrigger
  });

  const colors = palette || {
    stem: "#8a6a3d",
    stemDark: "#6b5028",
    vaneA: "#E76F51",         // primary vane color
    vaneB: "#F4A261",         // alternate vane color
    vaneShade: "#B0492F",     // shadow on folded half
    hub: "#FFFDF8",
    hubRim: "#C9A876",
  };
  const colorsRef = React.useRef(colors);
  React.useEffect(() => { colorsRef.current = colors; });
  const windRef = React.useRef(windStrength);
  React.useEffect(() => { windRef.current = windStrength; }, [windStrength]);

  // Track latest breath in ref for RAF
  React.useEffect(() => {
    stateRef.current.breath = breath;
  }, [breath]);

  // "end" event: a strong wind gust spikes spin
  React.useEffect(() => {
    if (endTrigger === stateRef.current.lastEndTrigger) return;
    stateRef.current.lastEndTrigger = endTrigger;
    stateRef.current.gust = 1;
    stateRef.current.burstFlash = 1;
    // Kick the pinwheel directly
    stateRef.current.spinVel += 18;
  }, [endTrigger]);

  // Animation loop
  React.useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const dpr = window.devicePixelRatio || 1;
    canvas.width = width * dpr;
    canvas.height = height * dpr;
    canvas.style.width = width + "px";
    canvas.style.height = height + "px";
    ctx.scale(dpr, dpr);

    const tick = () => {
      const now = performance.now() / 1000;
      const dt = Math.min(0.05, now - stateRef.current.lastT);
      stateRef.current.lastT = now;

      const breath = stateRef.current.breath;
      const breathN = breath / 100;

      // No sway — the stick is held still. Keep swayPhase advancing for any
      // helpers that read it but don't apply it to geometry.
      stateRef.current.swayPhase += dt * 0.5;
      const stemAngle = 0;

      const baseX = width / 2;
      const baseY = height - 80;
      const stemLen = height * 0.32;

      const headX = baseX;
      const headY = baseY - stemLen;
      const ctrl1X = baseX;
      const ctrl1Y = baseY - stemLen * 0.4;
      const ctrl2X = baseX;
      const ctrl2Y = baseY - stemLen * 0.85;

      // ---- Pinwheel spin physics ----
      // Target angular velocity scales with breath (and a bit with wind).
      // 0 breath  → ~0.3 rad/s (idle drift from ambient air)
      // 100 breath → ~10 rad/s (~1.6 rev/s)
      const wind = windRef.current;
      const targetVel =
        0.3 + breathN * (8 + wind * 4) + stateRef.current.gust * 12;

      // Inertia: ease toward target, plus gust decay
      const ease = 1 - Math.exp(-dt * 2.2);
      stateRef.current.spinVel += (targetVel - stateRef.current.spinVel) * ease;
      stateRef.current.gust *= Math.exp(-dt * 1.2);

      stateRef.current.spinAngle -= stateRef.current.spinVel * dt;

      // ---- Render ----
      ctx.clearRect(0, 0, width, height);
      drawStemAndLeaves(
        ctx,
        baseX, baseY,
        ctrl1X, ctrl1Y,
        ctrl2X, ctrl2Y,
        headX, headY,
        stemAngle, breathN, now,
        colorsRef.current,
        stateRef.current.swayPhase
      );
      drawPinwheel(
        ctx,
        headX, headY,
        stemAngle,
        stateRef.current.spinAngle,
        stateRef.current.spinVel,
        breathN,
        colorsRef.current
      );

      stateRef.current.burstFlash *= 0.92;

      if (showAxis) {
        ctx.strokeStyle = "rgba(255,0,0,0.3)";
        ctx.beginPath();
        ctx.moveTo(0, baseY);
        ctx.lineTo(width, baseY);
        ctx.stroke();
      }

      stateRef.current.rafId = requestAnimationFrame(tick);
    };

    stateRef.current.rafId = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(stateRef.current.rafId);
  }, [width, height, showAxis]);

  return (
    <canvas
      ref={canvasRef}
      style={{ display: "block", width: width + "px", height: height + "px" }}
    />
  );
};

// ---------- Drawing helpers ----------

function drawStemAndLeaves(
  ctx, baseX, baseY, c1x, c1y, c2x, c2y, headX, headY,
  stemAngle, breathN, t, c, swayPhase
) {
  // Ground shadow
  ctx.fillStyle = "rgba(0,0,0,0.08)";
  ctx.beginPath();
  ctx.ellipse(baseX, baseY + 4, 18, 4, 0, 0, TAU);
  ctx.fill();

  // Wooden stick — straight dowel
  ctx.strokeStyle = c.stem;
  ctx.lineWidth = 6;
  ctx.lineCap = "round";
  ctx.beginPath();
  ctx.moveTo(headX, headY);
  ctx.lineTo(baseX, baseY);
  ctx.stroke();

  // Highlight (left edge)
  ctx.strokeStyle = hexA("#FFFFFF", 0.22);
  ctx.lineWidth = 1.6;
  ctx.beginPath();
  ctx.moveTo(headX - 2, headY);
  ctx.lineTo(baseX - 2, baseY);
  ctx.stroke();

  // Dark edge (right side)
  ctx.strokeStyle = hexA(c.stemDark, 0.5);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.moveTo(headX + 2, headY);
  ctx.lineTo(baseX + 2, baseY);
  ctx.stroke();
}

/**
 * Draws the pinwheel: hub + vanes.
 *
 * Each vane is a curved triangular sail anchored at center, sweeping out
 * to its tip. Two halves per vane (light + shadow) suggest the paper fold.
 */
function drawPinwheel(ctx, cx, cy, stemAngle, spinAngle, spinVel, breathN, c) {
  const R = 130;                // outer radius
  const hubR = 12;
  const vanes = 6;

  // Motion-blur cue: when spinning fast, draw a faint disc
  const speedAbs = Math.abs(spinVel);
  if (speedAbs > 6) {
    const blurAlpha = Math.min(0.25, (speedAbs - 6) * 0.03);
    const grad = ctx.createRadialGradient(cx, cy, hubR, cx, cy, R);
    grad.addColorStop(0, hexA(c.vaneA, blurAlpha * 0.3));
    grad.addColorStop(0.6, hexA(c.vaneA, blurAlpha));
    grad.addColorStop(1, hexA(c.vaneA, 0));
    ctx.fillStyle = grad;
    ctx.beginPath();
    ctx.arc(cx, cy, R, 0, TAU);
    ctx.fill();
  }

  ctx.save();
  ctx.translate(cx, cy);
  ctx.rotate(spinAngle);

  // Vanes — alternate two colors so spin reads even at speed
  // Each vane is a bulgy curved sail using a cubic curve so the leading
  // edge bows out ("bauchig") rather than reading as a thin triangle.
  for (let i = 0; i < vanes; i++) {
    const baseA = (i / vanes) * TAU;
    const nextA = ((i + 1) / vanes) * TAU;
    const tipA = baseA + (nextA - baseA) * 0.62; // skew tip → curl
    const tipR = R;

    const tipX = Math.cos(tipA) * tipR;
    const tipY = Math.sin(tipA) * tipR;
    const edgeAX = Math.cos(baseA) * R * 0.05;
    const edgeAY = Math.sin(baseA) * R * 0.05;
    const edgeBX = Math.cos(nextA) * R * 0.05;
    const edgeBY = Math.sin(nextA) * R * 0.05;

    // Bulgy leading edge: bow OUTWARD past the straight chord (hub→tip).
    // Use two control points pushed beyond the chord so the curve balloons.
    const bulgeA1 = baseA + (nextA - baseA) * 0.05;
    const bulgeA2 = baseA + (nextA - baseA) * 0.40;
    const bulgeAX1 = Math.cos(bulgeA1) * R * 0.55;
    const bulgeAY1 = Math.sin(bulgeA1) * R * 0.55;
    const bulgeAX2 = Math.cos(bulgeA2) * R * 1.05;
    const bulgeAY2 = Math.sin(bulgeA2) * R * 1.05;

    // Trailing edge: bows back toward hub for the folded-paper feel
    const bulgeB1 = baseA + (nextA - baseA) * 0.78;
    const bulgeB2 = baseA + (nextA - baseA) * 0.95;
    const bulgeBX1 = Math.cos(bulgeB1) * R * 0.70;
    const bulgeBY1 = Math.sin(bulgeB1) * R * 0.70;
    const bulgeBX2 = Math.cos(bulgeB2) * R * 0.30;
    const bulgeBY2 = Math.sin(bulgeB2) * R * 0.30;

    const fill = i % 2 === 0 ? c.vaneA : c.vaneB;

    // Light half (leading bulge)
    ctx.fillStyle = fill;
    ctx.beginPath();
    ctx.moveTo(edgeAX, edgeAY);
    ctx.bezierCurveTo(bulgeAX1, bulgeAY1, bulgeAX2, bulgeAY2, tipX, tipY);
    ctx.lineTo(0, 0);
    ctx.closePath();
    ctx.fill();

    // Shadow half (folded paper) — fully opaque so the fold reads strongly.
    ctx.fillStyle = c.vaneShade;
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(tipX, tipY);
    ctx.bezierCurveTo(bulgeBX1, bulgeBY1, bulgeBX2, bulgeBY2, edgeBX, edgeBY);
    ctx.closePath();
    ctx.fill();

    // Crease line from hub → tip
    ctx.strokeStyle = hexA("#000000", 0.18);
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(tipX, tipY);
    ctx.stroke();
  }

  // Outer rim accent (subtle dotted ring on tips)
  // (skipped — keeps the look paper-clean)

  ctx.restore();

  // Hub — sits on top of the spinning vanes (does not rotate)
  // pin shadow
  ctx.fillStyle = "rgba(0,0,0,0.18)";
  ctx.beginPath();
  ctx.arc(cx + 1, cy + 1, hubR + 0.5, 0, TAU);
  ctx.fill();
  // pin head
  ctx.fillStyle = c.hub;
  ctx.beginPath();
  ctx.arc(cx, cy, hubR, 0, TAU);
  ctx.fill();
  // rim
  ctx.strokeStyle = c.hubRim;
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.arc(cx, cy, hubR, 0, TAU);
  ctx.stroke();
  // glint
  ctx.fillStyle = "rgba(255,255,255,0.8)";
  ctx.beginPath();
  ctx.arc(cx - hubR * 0.35, cy - hubR * 0.35, hubR * 0.32, 0, TAU);
  ctx.fill();
}

function hexA(hex, a) {
  const h = hex.replace("#", "");
  const r = parseInt(h.slice(0, 2), 16);
  const g = parseInt(h.slice(2, 4), 16);
  const b = parseInt(h.slice(4, 6), 16);
  return `rgba(${r},${g},${b},${a})`;
}

window.Pinwheel = Pinwheel;
