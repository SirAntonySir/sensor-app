/**
 * Procedural Dandelion Animation
 *
 * Rive-style state machine driven by a single 0–100 "breath" input
 * + a one-shot "end" event that releases all remaining seeds.
 *
 * Everything is computed per-frame from the breath value:
 *   - Stem sway and lean
 *   - Leaf rustle
 *   - Seed tremble and lift
 *   - Detach probability rises with breath
 *
 * Seeds are particles with simple physics: gravity, wind, drag, spin.
 */

const TAU = Math.PI * 2;

// ---------- Seed particle system ----------

class SeedParticle {
  constructor(angle, radius, headX, headY) {
    // angle/radius define the seed's home position on the seed head
    this.homeAngle = angle;
    this.homeRadius = radius;
    this.headX = headX;
    this.headY = headY;

    this.attached = true;
    this.x = 0;
    this.y = 0;
    this.vx = 0;
    this.vy = 0;
    this.rot = angle + Math.PI / 2;
    this.vrot = 0;
    this.life = 1;
    this.scale = 1;
    // Each seed has slight individuality so they don't move in lockstep
    this.jitterPhase = Math.random() * TAU;
    this.jitterAmp = 0.4 + Math.random() * 0.8;
    // Seeds detach much later — only when breath is well past the bend.
    // 78–98 means almost nothing leaves until you're near the top.
    this.detachThreshold = 78 + Math.random() * 20;
    this.released = false;
  }

  update(dt, t, breath, headX, headY, headTilt, wind, gravity) {
    this.headX = headX;
    this.headY = headY;

    if (this.attached) {
      // Tremble grows with breath
      const tremble = (breath / 100) ** 1.4 * this.jitterAmp;
      const wobbleX = Math.sin(t * 4 + this.jitterPhase) * tremble * 1.6;
      const wobbleY = Math.cos(t * 3.3 + this.jitterPhase) * tremble * 1.4;

      // Head recedes into depth → ring radius shrinks (perspective).
      const depthScale = 1 - (breath / 100) * 0.18;
      const radius = this.homeRadius * depthScale * (1 + (breath / 100) * 0.08);
      const angle = this.homeAngle + headTilt * 0.15;
      this.x = headX + Math.cos(angle) * radius + wobbleX;
      this.y = headY + Math.sin(angle) * radius + wobbleY;
      this.rot = angle + Math.PI / 2 + Math.sin(t * 3 + this.jitterPhase) * 0.15;
    } else {
      // Free-floating physics
      const turb =
        Math.sin(t * 1.6 + this.jitterPhase) * 8 +
        Math.cos(t * 2.4 + this.jitterPhase * 1.7) * 6;
      this.vx += (wind + turb * 0.05) * dt;
      this.vy += gravity * dt;
      // Air drag
      this.vx *= 0.985;
      this.vy *= 0.985;
      this.x += this.vx * dt * 60;
      this.y += this.vy * dt * 60;
      this.rot += this.vrot * dt;
      this.life -= dt * 0.18;
      this.scale = Math.max(0, Math.min(1, this.life * 1.4));
    }
  }

  release(force = 1) {
    if (!this.attached) return;
    this.attached = false;
    this.released = true;
    // Outward + upward velocity
    const a = this.homeAngle;
    const speed = (1.2 + Math.random() * 1.4) * force;
    this.vx = Math.cos(a) * speed * 0.6 + (Math.random() - 0.3) * 0.6;
    this.vy = Math.sin(a) * speed * 0.6 - (0.6 + Math.random() * 0.8) * force;
    this.vrot = (Math.random() - 0.5) * 4;
    this.life = 1;
  }
}

// ---------- The component ----------

const Dandelion = ({
  breath = 0,           // 0–100
  endTrigger = 0,       // increment to fire "end" event
  width = 600,
  height = 720,
  palette,
  windStrength = 0.4,
  showAxis = false,
}) => {
  const canvasRef = React.useRef(null);
  const stateRef = React.useRef({
    seeds: null,
    lastT: performance.now() / 1000,
    lastEndTrigger: 0,
    rafId: 0,
    swayPhase: Math.random() * TAU,
    breath: 0,
    burstFlash: 0,
  });

  const colors = palette || {
    bgTop: "#FFE6C7",
    bgBottom: "#F4B27A",
    sun: "#FFD08A",
    horizon: "#E89B5C",
    grass: "#7BA86B",
    stem: "#6B9A5D",
    stemDark: "#527A47",
    leaf: "#7BA86B",
    leafDark: "#5E8A52",
    seedFluff: "#FFFDF8",
    seedFluffShade: "#E8E4D4",
    seedCore: "#C9A876",
    seedStalk: "#8FAE7E",
    receptacle: "#9BB890",
  };
  const colorsRef = React.useRef(colors);
  React.useEffect(() => { colorsRef.current = colors; });
  const windRef = React.useRef(windStrength);
  React.useEffect(() => { windRef.current = windStrength; }, [windStrength]);

  // Initialize seeds once based on dimensions
  React.useEffect(() => {
    const seeds = [];
    // Multi-ring seed head
    const rings = [
      { count: 1, radius: 0, anglePhase: 0 },
      { count: 8, radius: 14, anglePhase: 0 },
      { count: 14, radius: 26, anglePhase: 0.2 },
      { count: 20, radius: 38, anglePhase: 0.4 },
      { count: 26, radius: 50, anglePhase: 0.6 },
      { count: 30, radius: 62, anglePhase: 0.8 },
    ];
    rings.forEach(({ count, radius, anglePhase }) => {
      if (count === 1) {
        seeds.push(new SeedParticle(0, 0, 0, 0));
        return;
      }
      for (let i = 0; i < count; i++) {
        const angle = (i / count) * TAU + anglePhase;
        seeds.push(new SeedParticle(angle, radius, 0, 0));
      }
    });
    stateRef.current.seeds = seeds;
  }, []);

  // Track latest breath value in ref so RAF reads fresh
  React.useEffect(() => {
    stateRef.current.breath = breath;
  }, [breath]);

  // "end" event: release all attached seeds with a burst
  React.useEffect(() => {
    if (endTrigger === stateRef.current.lastEndTrigger) return;
    stateRef.current.lastEndTrigger = endTrigger;
    const s = stateRef.current.seeds;
    if (!s) return;
    s.forEach((seed, i) => {
      if (seed.attached) {
        // Stagger releases slightly for a wave feel
        setTimeout(() => seed.release(1.2), i * 8);
      }
    });
    stateRef.current.burstFlash = 1;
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
      const seeds = stateRef.current.seeds;
      if (!seeds) {
        stateRef.current.rafId = requestAnimationFrame(tick);
        return;
      }

      // ---- Procedural rig values from breath ----
      // Sway is a gentle ambient wobble; the dominant motion as breath rises
      // is the stem leaning AWAY from camera (foreshortening, not swinging).
      stateRef.current.swayPhase += dt * (0.5 + breathN * 0.9);
      const sway = Math.sin(stateRef.current.swayPhase) * (1.5 + breathN * 4);
      const stemAngle = sway * (Math.PI / 180); // small lateral wobble only

      // "Bend away from camera" → vertical foreshortening of the stem.
      // 0 breath = full length, 100 breath = ~78% length (head pushed back).
      // Bend AWAY from camera: head recedes into depth. Stem reads slightly
      // longer (going up/back) and seed head shrinks (perspective).
      const foreshorten = 1 + breathN * 0.04;

      // Stem geometry
      const baseX = width / 2;
      const baseY = height - 80;
      const stemLen = height * 0.55 * foreshorten;

      // Cubic bend — base, control, head
      const headOffsetX = Math.sin(stemAngle) * stemLen;
      const headOffsetY = -Math.cos(stemAngle) * stemLen;
      const headX = baseX + headOffsetX;
      const headY = baseY + headOffsetY;
      const ctrl1X = baseX + headOffsetX * 0.15;
      const ctrl1Y = baseY - stemLen * 0.4;
      const ctrl2X = baseX + headOffsetX * 0.6;
      const ctrl2Y = baseY - stemLen * 0.85 + Math.sin(stateRef.current.swayPhase * 1.3) * 1.5;

      // Auto-detach: as breath crosses each seed's threshold, it releases
      // (only on rising breath, not when scrubbing back down)
      seeds.forEach((seed) => {
        if (seed.attached && breath >= seed.detachThreshold) {
          // Probabilistic per-frame release — slower than before so seeds
          // peel off gradually once they cross the threshold rather than
          // ripping off all at once.
          const over = breath - seed.detachThreshold;
          const p = Math.min(0.018, over * 0.0004) * (0.5 + breathN * 0.6);
          if (Math.random() < p) seed.release(0.7 + breathN * 0.6);
        }
        seed.update(
          dt,
          now,
          breath,
          headX,
          headY,
          stemAngle,
          windRef.current * (0.5 + breathN * 0.8),
          0.04
        );
      });

      // ---- Render ----
      ctx.clearRect(0, 0, width, height);
      drawStemAndLeaves(
        ctx,
        baseX,
        baseY,
        ctrl1X,
        ctrl1Y,
        ctrl2X,
        ctrl2Y,
        headX,
        headY,
        stemAngle,
        breathN,
        now,
        colorsRef.current,
        stateRef.current.swayPhase
      );
      drawSeedHead(ctx, headX, headY, stemAngle, breathN, colorsRef.current, seeds, now);

      // Burst flash decay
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

function drawScene(ctx, w, h, c, breathN, burstFlash) {
  // Sky gradient
  const sky = ctx.createLinearGradient(0, 0, 0, h);
  sky.addColorStop(0, c.bgTop);
  sky.addColorStop(1, c.bgBottom);
  ctx.fillStyle = sky;
  ctx.fillRect(0, 0, w, h);

  // Soft sun — pulses subtly with breath
  const sunR = 80 + breathN * 12 + burstFlash * 20;
  const sunX = w * 0.78;
  const sunY = h * 0.28;
  const sunGrad = ctx.createRadialGradient(sunX, sunY, 0, sunX, sunY, sunR * 2.2);
  sunGrad.addColorStop(0, hexA(c.sun, 0.55));
  sunGrad.addColorStop(0.5, hexA(c.sun, 0.18));
  sunGrad.addColorStop(1, hexA(c.sun, 0));
  ctx.fillStyle = sunGrad;
  ctx.beginPath();
  ctx.arc(sunX, sunY, sunR * 2.2, 0, TAU);
  ctx.fill();

  ctx.fillStyle = hexA(c.sun, 0.85);
  ctx.beginPath();
  ctx.arc(sunX, sunY, sunR, 0, TAU);
  ctx.fill();

  // Horizon hill
  ctx.fillStyle = c.horizon;
  ctx.beginPath();
  ctx.moveTo(0, h * 0.78);
  ctx.bezierCurveTo(w * 0.3, h * 0.72, w * 0.6, h * 0.82, w, h * 0.76);
  ctx.lineTo(w, h);
  ctx.lineTo(0, h);
  ctx.closePath();
  ctx.fill();

  // Grass foreground
  ctx.fillStyle = c.grass;
  ctx.beginPath();
  ctx.moveTo(0, h * 0.88);
  ctx.bezierCurveTo(w * 0.25, h * 0.85, w * 0.7, h * 0.92, w, h * 0.86);
  ctx.lineTo(w, h);
  ctx.lineTo(0, h);
  ctx.closePath();
  ctx.fill();

  // A few grass blades
  ctx.strokeStyle = c.stemDark;
  ctx.lineWidth = 2;
  ctx.lineCap = "round";
  for (let i = 0; i < 14; i++) {
    const x = (i / 14) * w + (i % 2) * 18;
    const yBase = h * 0.88 + (i % 3) * 6;
    ctx.beginPath();
    ctx.moveTo(x, yBase);
    ctx.quadraticCurveTo(x - 4, yBase - 16, x + 2, yBase - 24);
    ctx.stroke();
  }
}

function drawStemAndLeaves(
  ctx, baseX, baseY, c1x, c1y, c2x, c2y, headX, headY,
  stemAngle, breathN, t, c, swayPhase
) {
  // Stem shadow on ground
  ctx.fillStyle = "rgba(0,0,0,0.08)";
  ctx.beginPath();
  ctx.ellipse(baseX, baseY + 4, 28, 5, 0, 0, TAU);
  ctx.fill();

  // Main stem — drawn as a thick stroked bezier
  ctx.strokeStyle = c.stem;
  ctx.lineWidth = 6;
  ctx.lineCap = "round";
  ctx.beginPath();
  ctx.moveTo(baseX, baseY);
  ctx.bezierCurveTo(c1x, c1y, c2x, c2y, headX, headY);
  ctx.stroke();

  // Stem highlight (left edge)
  ctx.strokeStyle = hexA(c.seedFluff, 0.25);
  ctx.lineWidth = 1.6;
  ctx.beginPath();
  ctx.moveTo(baseX - 2, baseY);
  ctx.bezierCurveTo(c1x - 2, c1y, c2x - 2, c2y, headX - 2, headY);
  ctx.stroke();

  // Leaves at base — toothed dandelion leaves
  const leafSway = Math.sin(swayPhase * 1.1) * (1 + breathN * 4);
  drawLeaf(ctx, baseX - 4, baseY - 6, -50 + leafSway, 70, c);
  drawLeaf(ctx, baseX + 4, baseY - 4, 130 - leafSway * 0.7, 60, c);
  drawLeaf(ctx, baseX - 8, baseY - 14, -110 + leafSway * 0.6, 50, c);
}

function drawLeaf(ctx, x, y, angleDeg, len, c) {
  const a = angleDeg * (Math.PI / 180);
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(a);

  // Toothed leaf using a series of points
  ctx.fillStyle = c.leaf;
  ctx.beginPath();
  ctx.moveTo(0, 0);
  const teeth = 5;
  for (let i = 0; i <= teeth; i++) {
    const t = i / teeth;
    const px = t * len;
    const py = -Math.sin(t * Math.PI) * 14 - (i % 2) * 3;
    ctx.lineTo(px, py);
  }
  ctx.lineTo(len, 0);
  for (let i = teeth; i >= 0; i--) {
    const t = i / teeth;
    const px = t * len;
    const py = Math.sin(t * Math.PI) * 14 + (i % 2) * 3;
    ctx.lineTo(px, py);
  }
  ctx.closePath();
  ctx.fill();

  // Center vein
  ctx.strokeStyle = c.leafDark;
  ctx.lineWidth = 1.2;
  ctx.beginPath();
  ctx.moveTo(0, 0);
  ctx.lineTo(len * 0.95, 0);
  ctx.stroke();
  ctx.restore();
}

function drawSeedHead(ctx, headX, headY, stemAngle, breathN, c, seeds, t) {
  // Receptacle (the green base of the seed head)
  ctx.fillStyle = c.receptacle;
  ctx.beginPath();
  ctx.ellipse(headX, headY, 14, 9, stemAngle, 0, TAU);
  ctx.fill();

  // Soft halo "fluff" behind seeds — gives the puff its volume
  // Only render halo if there are still attached seeds
  const attachedCount = seeds.filter((s) => s.attached).length;
  const totalCount = seeds.length;
  const fullness = attachedCount / totalCount;
  if (fullness > 0.05) {
    const haloR = 90 * fullness ** 0.6;
    const halo = ctx.createRadialGradient(headX, headY, 0, headX, headY, haloR);
    halo.addColorStop(0, hexA(c.seedFluff, 0.75));
    halo.addColorStop(0.5, hexA(c.seedFluff, 0.4));
    halo.addColorStop(1, hexA(c.seedFluff, 0));
    ctx.fillStyle = halo;
    ctx.beginPath();
    ctx.arc(headX, headY, haloR, 0, TAU);
    ctx.fill();
  }

  // Draw all seeds (attached first so detached fly over)
  const attached = [];
  const detached = [];
  seeds.forEach((s) => (s.attached ? attached : detached).push(s));

  // Attached: draw stalk from receptacle to seed, then pappus
  attached.forEach((s) => {
    const stalkEnd = { x: s.x, y: s.y };
    const stalkStart = { x: headX, y: headY };
    ctx.strokeStyle = hexA(c.seedStalk, 0.55);
    ctx.lineWidth = 0.8;
    ctx.beginPath();
    ctx.moveTo(stalkStart.x, stalkStart.y);
    ctx.lineTo(stalkEnd.x, stalkEnd.y);
    ctx.stroke();
    drawSeed(ctx, s, c, false);
  });

  detached.forEach((s) => {
    if (s.life > 0) drawSeed(ctx, s, c, true);
  });
}

function drawSeed(ctx, s, c, floating) {
  if (s.scale <= 0) return;
  ctx.save();
  ctx.translate(s.x, s.y);
  ctx.rotate(s.rot);
  ctx.scale(s.scale, s.scale);
  ctx.globalAlpha = floating ? Math.max(0, s.life) : 1;

  // Pappus — radial fluff lines (the parachute)
  const fluffR = 11;
  // Soft fluff fill (drawn first, behind spokes)
  ctx.fillStyle = hexA(c.seedFluff, 0.7);
  ctx.beginPath();
  ctx.arc(0, 0, fluffR * 0.85, 0, TAU);
  ctx.fill();

  ctx.strokeStyle = c.seedFluff;
  ctx.lineWidth = 1.6;
  ctx.lineCap = "round";
  const spokes = 11;
  for (let i = 0; i < spokes; i++) {
    const a = (i / spokes) * TAU;
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(Math.cos(a) * fluffR, Math.sin(a) * fluffR);
    ctx.stroke();
  }
  // Bright core dot
  ctx.fillStyle = c.seedFluff;
  ctx.beginPath();
  ctx.arc(0, 0, 2, 0, TAU);
  ctx.fill();

  // Seed body — small teardrop hanging "below" the pappus
  ctx.fillStyle = c.seedCore;
  ctx.beginPath();
  ctx.ellipse(0, fluffR + 3, 1.6, 3.5, 0, 0, TAU);
  ctx.fill();

  ctx.restore();
}

function hexA(hex, a) {
  const h = hex.replace("#", "");
  const r = parseInt(h.slice(0, 2), 16);
  const g = parseInt(h.slice(2, 4), 16);
  const b = parseInt(h.slice(4, 6), 16);
  return `rgba(${r},${g},${b},${a})`;
}

window.Dandelion = Dandelion;
