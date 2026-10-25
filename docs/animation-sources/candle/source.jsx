/**
 * Procedural Candle Animation
 *
 * Same input contract as the dandelion / pinwheel:
 *   - breath: 0–100 → drives flame lean, flicker amplitude, smoke
 *   - endTrigger: increment to fire "blow out" (flame snuffs, smoke rises)
 *
 * Visual model:
 *   - A candle (cylindrical body with a soft top) sitting on a small base.
 *   - A wick.
 *   - A flame (teardrop, two-tone) that leans away from "wind" (breath),
 *     flickers, and shrinks under heavy breath. Past a threshold, it
 *     gutters out automatically. The "End" button forces an immediate
 *     blow-out.
 *   - On blow-out: a wisp of smoke rises and curls.
 */

const TAU = Math.PI * 2;

// ---- Smoke particle ----
class SmokePuff {
  constructor(x, y, life = 1, vx = 0, vy = -0.6) {
    this.x = x;
    this.y = y;
    this.vx = vx;
    this.vy = vy;
    this.life = life;
    this.maxLife = life;
    this.size = 2 + Math.random() * 3;
    this.phase = Math.random() * TAU;
  }
  update(dt, t, wind) {
    // Gentle upward drift with curl. Reaches a terminal rise speed instead
    // of accelerating forever — keeps puffs from shooting off the top.
    const age = 1 - this.life / this.maxLife;
    const curl = Math.sin(t * 1.6 + this.phase) * (0.25 + age * 0.45);
    this.vx += (curl + wind * 0.4) * dt;
    this.vx *= 0.95;
    // Light buoyancy + drag, capped so smoke doesn't levitate too fast
    this.vy -= dt * 0.35;
    this.vy *= 0.985;
    this.vy = Math.max(-1.4, this.vy);
    this.x += this.vx * dt * 60;
    this.y += this.vy * dt * 60;
    this.size += dt * 6;
    this.life -= dt * 0.5;
  }
}

const Candle = ({
  breath = 0,
  endTrigger = 0,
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
    breath: 0,
    flickerPhase: Math.random() * TAU,
    // Flame health: 1 = full, 0 = out
    flameHealth: 1,
    // Smooth lean (low-pass on breath-driven target)
    flameLean: 0,
    // Smoke
    puffs: [],
    smokeEmitT: 0,
    blewOut: false,    // latched: true once fully extinguished
    relightT: 0,       // grace timer before re-lighting after breath returns to 0
  });

  const colors = palette || {
    candle: "#F1E2C8",
    candleShade: "#C9B488",
    candleRim: "#FFF6E2",
    base: "#3a2f24",
    wick: "#2a2118",
    wickGlow: "#FFB347",
    flameOuter: "#FF8B3A",
    flameInner: "#FFD27A",
    flameCore: "#FFFBE2",
    smoke: "#D8D2C4",
  };
  const colorsRef = React.useRef(colors);
  React.useEffect(() => { colorsRef.current = colors; });
  const windRef = React.useRef(windStrength);
  React.useEffect(() => { windRef.current = windStrength; }, [windStrength]);

  React.useEffect(() => {
    stateRef.current.breath = breath;
  }, [breath]);

  // "end" event: forced blow-out
  React.useEffect(() => {
    if (endTrigger === stateRef.current.lastEndTrigger) return;
    stateRef.current.lastEndTrigger = endTrigger;
    // Defer: actual extinguish happens at top of next tick where we know cx/wickTopY.
    stateRef.current.pendingExtinguish = true;
  }, [endTrigger]);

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
      const wind = windRef.current;
      const s = stateRef.current;

      // Geometry
      const cx = width / 2;
      const groundY = height - 80;
      const candleW = 70;
      const candleH = Math.min(260, height * 0.42);
      const candleTopY = groundY - candleH;
      const wickBaseY = candleTopY + 2;
      const wickTopY = wickBaseY - 16;

      // Handle deferred blow-out now that we know wick position
      if (s.pendingExtinguish) {
        s.pendingExtinguish = false;
        extinguish(s, cx, wickTopY);
      }

      // ---- Flame state machine ----
      // Lean target: stronger breath ⇒ flame leans further (and right, since
      // wind blows from camera). Smooth toward target.
      const leanTarget = breathN * 0.9 + wind * 0.15;
      s.flameLean += (leanTarget - s.flameLean) * (1 - Math.exp(-dt * 6));

      // Flicker
      s.flickerPhase += dt * (8 + breathN * 6);
      const flicker =
        Math.sin(s.flickerPhase) * 0.08 +
        Math.sin(s.flickerPhase * 2.3 + 1.1) * 0.05;

      // Health: heavy breath erodes the flame; light breath lets it recover
      // unless we've latched into "blewOut".
      if (!s.blewOut) {
        if (breathN > 0.7) {
          // Above 70%, start guttering. Above 92% goes out fast.
          const erode = (breathN - 0.7) * (breathN > 0.92 ? 4 : 1.2);
          s.flameHealth -= erode * dt;
        } else {
          s.flameHealth += dt * 0.5;
        }
        s.flameHealth = Math.max(0, Math.min(1, s.flameHealth));
        if (s.flameHealth <= 0.001) {
          extinguish(s, cx, wickTopY);
        }
      } else {
        // Re-light after breath fully drops back to ~0 for a moment
        if (breath < 5) {
          s.relightT += dt;
          if (s.relightT > 1.2) {
            s.blewOut = false;
            s.flameHealth = 0.05; // tiny spark, will grow
            s.relightT = 0;
          }
        } else {
          s.relightT = 0;
        }
      }

      // ---- Smoke ----
      // Emit a constant whisper of smoke when blown out (decays);
      // emit a burst the moment we extinguish (handled in extinguish()).
      s.smokeEmitT -= dt;
      if (s.blewOut && s.smokeEmitT <= 0 && s.puffs.length < 80) {
        s.puffs.push(
          new SmokePuff(
            cx + (Math.random() - 0.5) * 4,
            wickTopY + 4,
            1.6 + Math.random() * 0.5,
            (Math.random() - 0.5) * 0.4,
            -0.7 - Math.random() * 0.3
          )
        );
        s.smokeEmitT = 0.07 + Math.random() * 0.07;
      }
      // Update + cull puffs
      s.puffs.forEach((p) => p.update(dt, now, wind * 0.6));
      s.puffs = s.puffs.filter((p) => p.life > 0);

      // ---- Render ----
      ctx.clearRect(0, 0, width, height);

      // Ground shadow
      ctx.fillStyle = "rgba(0,0,0,0.10)";
      ctx.beginPath();
      ctx.ellipse(cx, groundY + 6, candleW * 0.8, 6, 0, 0, TAU);
      ctx.fill();

      // Warm glow halo around candle (only when lit)
      if (s.flameHealth > 0.05) {
        const glowR = 180 * s.flameHealth;
        const glow = ctx.createRadialGradient(cx, wickTopY, 0, cx, wickTopY, glowR);
        glow.addColorStop(0, hexA(colorsRef.current.flameOuter, 0.18 * s.flameHealth));
        glow.addColorStop(0.4, hexA(colorsRef.current.flameOuter, 0.08 * s.flameHealth));
        glow.addColorStop(1, hexA(colorsRef.current.flameOuter, 0));
        ctx.fillStyle = glow;
        ctx.beginPath();
        ctx.arc(cx, wickTopY, glowR, 0, TAU);
        ctx.fill();
      }

      drawCandle(ctx, cx, groundY, candleW, candleH, s.flameHealth, colorsRef.current);
      drawWick(ctx, cx, wickBaseY, wickTopY, s.flameHealth, colorsRef.current);

      // Flame (only if alive)
      if (s.flameHealth > 0.005) {
        drawFlame(
          ctx,
          cx,
          wickTopY,
          s.flameLean,
          flicker,
          s.flameHealth,
          colorsRef.current
        );
      }

      // Smoke on top of everything
      drawSmoke(ctx, s.puffs, colorsRef.current);

      if (showAxis) {
        ctx.strokeStyle = "rgba(255,0,0,0.3)";
        ctx.beginPath();
        ctx.moveTo(0, groundY);
        ctx.lineTo(width, groundY);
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

function extinguish(s, cx = 0, wickTopY = 0) {
  if (s.blewOut) return;
  s.blewOut = true;
  s.flameHealth = 0;
  s.relightT = 0;
  // Burst of smoke at the moment of snuffing
  for (let i = 0; i < 14; i++) {
    s.puffs.push(
      new SmokePuff(
        cx + (Math.random() - 0.5) * 6,
        wickTopY + (Math.random() - 0.5) * 4,
        1.6 + Math.random() * 0.5,
        (Math.random() - 0.5) * 0.9,
        -0.9 - Math.random() * 0.5
      )
    );
  }
}

// ---------- Drawing helpers ----------

function drawCandle(ctx, cx, groundY, w, h, flameHealth, c) {
  const top = groundY - h;
  const halfW = w / 2;

  // Soft cast shadow on the ground beneath the candle
  ctx.fillStyle = hexA("#000000", 0.22);
  ctx.beginPath();
  ctx.ellipse(cx + 3, groundY + 2, halfW + 14, 5, 0, 0, TAU);
  ctx.fill();

  // Body — flat top approximated by a curve, bottom rests on shadow
  ctx.fillStyle = c.candle;
  ctx.beginPath();
  ctx.moveTo(cx - halfW, top + 6);
  ctx.quadraticCurveTo(cx, top - 4, cx + halfW, top + 6);
  ctx.lineTo(cx + halfW, groundY - 1);
  // Subtle rounded foot so the bottom doesn't look razor-cut
  ctx.quadraticCurveTo(cx + halfW, groundY + 2, cx + halfW - 3, groundY + 2);
  ctx.lineTo(cx - halfW + 3, groundY + 2);
  ctx.quadraticCurveTo(cx - halfW, groundY + 2, cx - halfW, groundY - 1);
  ctx.closePath();
  ctx.fill();

  // Right shadow
  ctx.fillStyle = c.candleShade;
  ctx.beginPath();
  ctx.moveTo(cx + halfW * 0.55, top + 4);
  ctx.lineTo(cx + halfW, top + 6);
  ctx.lineTo(cx + halfW, groundY);
  ctx.lineTo(cx + halfW * 0.55, groundY);
  ctx.closePath();
  ctx.fill();

  // Left rim highlight
  ctx.fillStyle = c.candleRim;
  ctx.fillRect(cx - halfW + 3, top + 8, 4, h - 14);

  // Top dish (the well around the wick) — slightly darker when lit (melted wax)
  ctx.fillStyle = flameHealth > 0.1 ? c.candleShade : c.candleRim;
  ctx.beginPath();
  ctx.ellipse(cx, top + 4, halfW - 4, 6, 0, 0, TAU);
  ctx.fill();

  // Soft top highlight
  ctx.fillStyle = c.candleRim;
  ctx.beginPath();
  ctx.ellipse(cx - 2, top + 2, halfW - 10, 3, 0, 0, TAU);
  ctx.fill();

  // A soft contact shade where the candle meets the ground (anchors it)
  const footGrad = ctx.createLinearGradient(0, groundY - 8, 0, groundY + 2);
  footGrad.addColorStop(0, hexA("#000000", 0));
  footGrad.addColorStop(1, hexA("#000000", 0.25));
  ctx.fillStyle = footGrad;
  ctx.beginPath();
  ctx.moveTo(cx - halfW + 1, groundY - 8);
  ctx.lineTo(cx + halfW - 1, groundY - 8);
  ctx.lineTo(cx + halfW - 1, groundY + 1);
  ctx.lineTo(cx - halfW + 1, groundY + 1);
  ctx.closePath();
  ctx.fill();
}

function drawWick(ctx, cx, baseY, topY, flameHealth, c) {
  // Wick stalk: dark when out, glowing orange when lit
  const lit = flameHealth > 0.05;
  ctx.strokeStyle = lit ? c.wickGlow : c.wick;
  ctx.lineWidth = 2;
  ctx.lineCap = "round";
  ctx.beginPath();
  ctx.moveTo(cx, baseY);
  ctx.lineTo(cx, topY);
  ctx.stroke();

  // Charred tip
  ctx.fillStyle = c.wick;
  ctx.beginPath();
  ctx.arc(cx, topY, 1.6, 0, TAU);
  ctx.fill();
}

function drawFlame(ctx, cx, topY, lean, flicker, health, c) {
  // Flame size scales with health; lean tilts it (positive = bend to right).
  const size = 0.5 + health * 0.85 + flicker * 0.35 * health;
  const baseW = 11 * size;
  const flameH = 44 * size;

  // Tip position with lean; lean curves the body, not just the tip
  const tipDX = lean * flameH * 0.55;
  const tipDY = -flameH;

  ctx.save();
  ctx.translate(cx, topY);

  // Build the outer flame as an asymmetric teardrop. The leading edge
  // (windward side) is pulled in tighter; the trailing edge bulges,
  // giving the flame the classic comma-leaning shape.
  const leftBow = -baseW * (1.0 - lean * 0.35);   // tighter on lean side
  const rightBow = baseW * (1.0 + lean * 0.45);   // bulges on trailing side
  const midY = -flameH * 0.45;

  // ── Outer flame: gradient orange → translucent at edge ──
  const outerGrad = ctx.createRadialGradient(
    tipDX * 0.3, midY, 1,
    tipDX * 0.3, midY, flameH * 0.95
  );
  outerGrad.addColorStop(0, hexA(c.flameInner, 0.95));
  outerGrad.addColorStop(0.55, hexA(c.flameOuter, 0.95));
  outerGrad.addColorStop(1, hexA(c.flameOuter, 0));
  ctx.fillStyle = outerGrad;
  ctx.beginPath();
  ctx.moveTo(0, 3);
  // Left side up to tip
  ctx.bezierCurveTo(
    leftBow * 0.9, -flameH * 0.15,
    tipDX + leftBow * 0.35, tipDY + flameH * 0.30,
    tipDX, tipDY
  );
  // Right side back down
  ctx.bezierCurveTo(
    tipDX + rightBow * 0.35, tipDY + flameH * 0.30,
    rightBow * 0.9, -flameH * 0.15,
    0, 3
  );
  ctx.closePath();
  ctx.fill();

  // ── Cool blue base: a thin bluish glow at the wick ──
  if (health > 0.2) {
    const baseGrad = ctx.createRadialGradient(0, 0, 0, 0, 0, baseW * 1.2);
    baseGrad.addColorStop(0, hexA("#7AC8FF", 0.55 * health));
    baseGrad.addColorStop(0.6, hexA("#7AC8FF", 0.18 * health));
    baseGrad.addColorStop(1, hexA("#7AC8FF", 0));
    ctx.fillStyle = baseGrad;
    ctx.beginPath();
    ctx.ellipse(0, 0, baseW * 1.1, baseW * 0.7, 0, 0, TAU);
    ctx.fill();
  }

  // ── Inner flame: brighter, tighter teardrop ──
  const innerH = flameH * 0.68;
  const innerW = baseW * 0.55;
  const innerTipDX = tipDX * 0.7;
  const innerTipDY = -innerH;
  const innerLeft = -innerW * (1.0 - lean * 0.35);
  const innerRight = innerW * (1.0 + lean * 0.45);

  ctx.fillStyle = c.flameInner;
  ctx.beginPath();
  ctx.moveTo(0, 1);
  ctx.bezierCurveTo(
    innerLeft * 0.9, -innerH * 0.18,
    innerTipDX + innerLeft * 0.4, innerTipDY + innerH * 0.32,
    innerTipDX, innerTipDY
  );
  ctx.bezierCurveTo(
    innerTipDX + innerRight * 0.4, innerTipDY + innerH * 0.32,
    innerRight * 0.9, -innerH * 0.18,
    0, 1
  );
  ctx.closePath();
  ctx.fill();

  // ── Hot core: small white-yellow blob at lower-mid ──
  ctx.fillStyle = c.flameCore;
  ctx.globalAlpha = 0.85 * health;
  ctx.beginPath();
  const coreY = -flameH * 0.30;
  const coreX = tipDX * 0.3;
  // Match the flame's lean angle (tip offset / height). Positive lean
  // tilts to the right; the ellipse rotates the same direction as the body.
  const coreAngle = Math.atan2(tipDX, flameH);
  ctx.ellipse(
    coreX, coreY,
    innerW * 0.40,
    innerH * 0.28,
    coreAngle,
    0, TAU
  );
  ctx.fill();
  ctx.globalAlpha = 1;

  ctx.restore();
}

function drawSmoke(ctx, puffs, c) {
  ctx.save();
  for (const p of puffs) {
    const a = Math.max(0, p.life / p.maxLife) * 0.4;
    ctx.fillStyle = hexA(c.smoke, a);
    ctx.beginPath();
    ctx.arc(p.x, p.y, p.size, 0, TAU);
    ctx.fill();
  }
  ctx.restore();
}

function hexA(hex, a) {
  const h = hex.replace("#", "");
  const r = parseInt(h.slice(0, 2), 16);
  const g = parseInt(h.slice(2, 4), 16);
  const b = parseInt(h.slice(4, 6), 16);
  return `rgba(${r},${g},${b},${a})`;
}

// Pinwheel/dandelion mirror: expose component on window.
window.Candle = Candle;
