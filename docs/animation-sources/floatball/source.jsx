/**
 * Procedural Floating-Ball Animation
 *
 * Same input contract as the other breath toys:
 *   - breath: 0–100 → drives airflow strength inside the tube
 *   - endTrigger: increment to fire a "burst" (ball pops to top, settles)
 *
 * Visual model:
 *   - A tall vertical glass tube standing on a small base. Walls are
 *     translucent with subtle highlights and rim shadows.
 *   - A lightweight ball (radius < tube inner radius) sits on the airflow.
 *     Its rest height is proportional to breath; jitter from the airflow
 *     pushes it sideways, where it bounces softly off the walls. A small
 *     amount of spin gives it a dancing quality.
 *   - Airflow is hinted with rising streak particles inside the tube.
 */

const FB_TAU = Math.PI * 2;

// ── Airflow streak particle: thin vertical wisp rising inside the tube ──
class FlowStreak {
  constructor(x, y, life, vy) {
    this.x = x;
    this.y = y;
    this.vx = 0;
    this.vy = vy;
    this.life = life;
    this.maxLife = life;
    this.len = 8 + Math.random() * 14;
    this.phase = Math.random() * FB_TAU;
  }
  update(dt, t) {
    // Gentle horizontal sway as it rises
    this.vx = Math.sin(t * 2.2 + this.phase) * 0.4;
    this.x += this.vx * dt * 60;
    this.y += this.vy * dt * 60;
    this.life -= dt;
  }
}

const FloatBall = ({
  breath = 0,
  endTrigger = 0,
  width = 600,
  height = 720,
  palette,
}) => {
  const canvasRef = React.useRef(null);
  const stateRef = React.useRef({
    lastT: performance.now() / 1000,
    lastEndTrigger: 0,
    rafId: 0,
    breath: 0,
    // Ball physics in tube-local coordinates (origin = tube center, y up)
    ballX: 0,         // horizontal offset from tube center
    ballY: 0,         // height above tube floor (px)
    ballVX: 0,
    ballVY: 0,
    ballSpin: 0,      // angular velocity (rad/s)
    ballAngle: 0,
    // Airflow
    streaks: [],
    streakEmitT: 0,
    burstT: 0,        // when > 0, applies an upward kick
    // Geometry cache (set every frame from layout)
    geom: null,
  });

  const colors = palette || {
    glass: "#CFE3EC",
    glassRim: "#FFFFFF",
    glassShade: "#7FA3B3",
    base: "#3A2F26",
    baseRim: "#5B4A3C",
    ball: "#FF6B6B",
    ballHi: "#FFD0D0",
    ballShade: "#A03030",
    flow: "#9DB8C4",
    bg: "transparent",
  };
  const colorsRef = React.useRef(colors);
  React.useEffect(() => { colorsRef.current = colors; });

  React.useEffect(() => { stateRef.current.breath = breath; }, [breath]);

  React.useEffect(() => {
    if (endTrigger === stateRef.current.lastEndTrigger) return;
    stateRef.current.lastEndTrigger = endTrigger;
    stateRef.current.burstT = 0.45; // ~half-second strong upward gust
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
      const t = now;
      const s = stateRef.current;
      const c = colorsRef.current;

      // ── Layout ──
      const cx = width / 2;
      const groundY = height * 0.86;
      const tubeH = Math.min(520, height * 0.72);
      const tubeOuterR = 56;        // tube outer radius
      const tubeWall = 6;           // wall thickness
      const tubeInnerR = tubeOuterR - tubeWall;
      const tubeTop = groundY - tubeH;
      const tubeFloor = groundY - 14; // inside floor (sits on the base)

      const ballR = 26;             // ball radius (smaller than inner radius)
      // Working tube travel for ball center:
      const yMin = 0;                                  // resting on floor
      const yMax = tubeH - 60 - ballR;                 // stop well below rim
      const xMax = tubeInnerR - ballR - 2;             // wall clearance for center

      s.geom = { cx, groundY, tubeOuterR, tubeInnerR, tubeWall,
                 tubeTop, tubeFloor, ballR, yMin, yMax, xMax };

      // ── Airflow: target ball height proportional to breath ──
      const breath01 = Math.max(0, Math.min(1, s.breath / 100));
      // Burst gives an extra kick that decays
      let burst = 0;
      if (s.burstT > 0) {
        burst = s.burstT / 0.45;        // 1 → 0
        s.burstT = Math.max(0, s.burstT - dt);
      }
      // Effective "lift" — how much air is pushing up
      const lift = breath01 + burst * 1.6;

      // Airflow magnitude (turbulence amplitude grows with lift)
      const turbulence = 0.7 + lift * 1.6;

      // Proximity to ceiling: 0 at floor, 1 right at yMax. Used to bleed
      // off vertical velocity (air thins / spills out the open top) and
      // boost lateral chaos so the ball dances rather than punches up.
      const heightFrac = Math.max(0, Math.min(1, s.ballY / Math.max(1, yMax)));
      const nearTop = Math.pow(heightFrac, 2.2);   // ramps up sharply near top
      const danceBoost = 1 + nearTop * 1.6;        // lateral chaos multiplier near top

      // ── Ball physics ──
      // Vertical: airflow pushes up against gravity. Equilibrium tracks `lift`
      // but the spring is very loose and damping is minimal, so the ball
      // overshoots dramatically, bobs, and gets shoved around — chaos.
      // Equilibrium pulls toward ~85% of yMax so the natural rest height
      // is below the rim even at full breath.
      const targetY = lift * yMax * 0.85;
      const verticalSpring = 3.8;
      // Damping rises sharply near the top — the ball "slows" as it nears
      // the rim, like air spilling out instead of supporting it.
      const verticalDamp = 0.8 + nearTop * 6.0;
      const ay = (targetY - s.ballY) * verticalSpring - s.ballVY * verticalDamp;
      // Big multi-frequency airflow jitter on Y — turbulence pockets.
      // Vertical jitter is suppressed near the top (less push); lateral
      // jitter is amplified by danceBoost below.
      const jitterY =
        (Math.sin(t * 7.3) * 1.4 +
         Math.sin(t * 3.1 + 1.2) * 2.2 +
         Math.sin(t * 11.2 + 0.7) * 1.1 +
         Math.sin(t * 1.7 + 2.4) * 3.0 +
         Math.sin(t * 0.83 + 0.5) * 4.0) * turbulence * 22 * (1 - nearTop * 0.7);
      // Random gust events — sudden stronger kicks (also fade near top)
      const gust = (Math.random() < 0.04
        ? (Math.random() - 0.3) * 180 * lift * (1 - nearTop * 0.8)
        : 0);
      s.ballVY += (ay + jitterY + gust) * dt;
      s.ballY += s.ballVY * dt;
      // Floor / ceiling clamp (ceiling now mostly cosmetic — the velocity
      // damping above usually keeps the ball off it).
      if (s.ballY < yMin) {
        s.ballY = yMin;
        if (s.ballVY < 0) s.ballVY = -s.ballVY * 0.35; // soft bounce on floor
      }
      if (s.ballY > yMax) {
        s.ballY = yMax;
        if (s.ballVY > 0) s.ballVY = -s.ballVY * 0.2;  // very soft, mostly absorbed
      }

      // Horizontal: random walk driven by airflow turbulence + a soft
      // restoring force toward center. Lateral chaos increases near the
      // top (danceBoost) so the ball really dances up there.
      const lateralForce =
        (Math.sin(t * 4.7 + 0.6) * 1.0 +
         Math.sin(t * 2.3) * 0.9 +
         Math.sin(t * 8.1 + 1.5) * 0.6 +
         Math.sin(t * 0.95 + 3.1) * 1.3) * turbulence * 38 * danceBoost;
      const lateralGust = (Math.random() < 0.05
        ? (Math.random() - 0.5) * 220 * lift * danceBoost
        : 0);
      const center = -s.ballX * 1.6;
      s.ballVX += (lateralForce + lateralGust + center) * dt;
      s.ballVX *= Math.exp(-1.1 * dt);
      s.ballX += s.ballVX * dt;
      // Wall bounce
      if (s.ballX > xMax) {
        s.ballX = xMax;
        if (s.ballVX > 0) {
          s.ballVX = -s.ballVX * 0.55;
          s.ballSpin -= 4;               // wall kick adds spin
        }
      } else if (s.ballX < -xMax) {
        s.ballX = -xMax;
        if (s.ballVX < 0) {
          s.ballVX = -s.ballVX * 0.55;
          s.ballSpin += 4;
        }
      }

      // Spin: damp toward something proportional to lateral velocity
      s.ballSpin += (s.ballVX * 0.05 - s.ballSpin) * Math.min(1, dt * 3);
      s.ballAngle += s.ballSpin * dt;

      // ── Airflow streaks: emit while there is lift ──
      s.streakEmitT -= dt;
      const emitRate = 0.05 - lift * 0.025; // higher lift = more streaks
      if (lift > 0.05 && s.streakEmitT <= 0) {
        const sx = (Math.random() - 0.5) * (tubeInnerR - 4) * 2;
        const startY = 4;
        const speed = -(40 + lift * 90 + Math.random() * 30);
        const life = 1.2 + Math.random() * 0.6;
        s.streaks.push(new FlowStreak(sx, startY, life, speed));
        s.streakEmitT = Math.max(0.012, emitRate);
      }
      for (const st of s.streaks) st.update(dt, t);
      // Streaks live in tube-local y (0 = floor, +y up). Cull when above top
      // or expired.
      s.streaks = s.streaks.filter((st) => st.life > 0 && st.y < tubeH);

      // ── Render ──
      ctx.clearRect(0, 0, width, height);
      drawBase(ctx, cx, groundY, tubeOuterR + 22, c);
      drawTubeBack(ctx, cx, tubeTop, tubeOuterR, tubeInnerR, tubeWall, tubeH, c);

      // Inside the tube: clip to inner cylinder so streaks/ball don't leak
      ctx.save();
      ctx.beginPath();
      ctx.rect(cx - tubeInnerR, tubeTop + 4, tubeInnerR * 2, tubeH - 4);
      ctx.clip();

      drawStreaks(ctx, cx, tubeFloor, s.streaks, c);
      drawBall(
        ctx,
        cx + s.ballX,
        tubeFloor - s.ballY,
        ballR,
        s.ballAngle,
        c
      );

      ctx.restore();

      drawTubeFront(ctx, cx, tubeTop, tubeOuterR, tubeInnerR, tubeWall, tubeH, c);

      stateRef.current.rafId = requestAnimationFrame(tick);
    };
    stateRef.current.rafId = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(stateRef.current.rafId);
  }, [width, height]);

  return <canvas ref={canvasRef} />;
};

// ───────── Drawing helpers ─────────

function drawBase(ctx, cx, groundY, halfW, c) {
  // Soft cast shadow
  ctx.fillStyle = fbHexA("#000000", 0.22);
  ctx.beginPath();
  ctx.ellipse(cx + 3, groundY + 8, halfW + 18, 7, 0, 0, FB_TAU);
  ctx.fill();

  // Wooden disc base
  const baseH = 18;
  ctx.fillStyle = c.base;
  ctx.beginPath();
  ctx.ellipse(cx, groundY + baseH / 2, halfW, baseH / 2, 0, 0, FB_TAU);
  ctx.fill();
  // Top oval (lighter rim)
  ctx.fillStyle = c.baseRim;
  ctx.beginPath();
  ctx.ellipse(cx, groundY - 2, halfW - 1, 6, 0, 0, FB_TAU);
  ctx.fill();
  // Inner shadow on top oval
  ctx.fillStyle = fbHexA("#000000", 0.22);
  ctx.beginPath();
  ctx.ellipse(cx, groundY - 1, halfW - 4, 4.5, 0, 0, FB_TAU);
  ctx.fill();
}

function drawTubeBack(ctx, cx, topY, outerR, innerR, wall, tubeH, c) {
  // Back half of an OPEN cylinder. Top opening curve matches the bottom
  // (same shallow ellipse) so the cylinder reads consistently.
  const bodyTop = topY;
  const bodyBottom = topY + tubeH;
  const rimYR = 5;              // matches bottom outer ellipse y-radius

  // Translucent body fill — straight cylinder.
  const grad = ctx.createLinearGradient(cx - outerR, 0, cx + outerR, 0);
  grad.addColorStop(0, fbHexA(c.glassShade, 0.30));
  grad.addColorStop(0.5, fbHexA(c.glass, 0.14));
  grad.addColorStop(1, fbHexA(c.glassShade, 0.30));
  ctx.fillStyle = grad;
  ctx.fillRect(cx - outerR, bodyTop, outerR * 2, tubeH);

  // Far (back) inner wall arc — a faint glass-tinted line giving the
  // mouth a touch of depth without going dark.
  ctx.fillStyle = fbHexA(c.glassShade, 0.28);
  ctx.beginPath();
  ctx.ellipse(cx, bodyTop + 1, innerR, rimYR - 1, 0, Math.PI, FB_TAU);
  ctx.fill();

  // Subtle inner back-wall shading down the column
  ctx.fillStyle = fbHexA(c.glassShade, 0.10);
  ctx.fillRect(cx - innerR, bodyTop + 4, innerR * 2, tubeH - 6);
}

function drawTubeFront(ctx, cx, topY, outerR, innerR, wall, tubeH, c) {
  const bodyTop = topY;
  const bodyBottom = topY + tubeH;
  const rimYR = 5;             // matches drawTubeBack and bottom rim
  const rimYRInner = rimYR - 1;

  // Outer side outlines (vertical only — top is OPEN)
  ctx.strokeStyle = fbHexA(c.glassShade, 0.7);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.moveTo(cx - outerR, bodyTop);
  ctx.lineTo(cx - outerR, bodyBottom);
  ctx.moveTo(cx + outerR, bodyTop);
  ctx.lineTo(cx + outerR, bodyBottom);
  ctx.stroke();

  // Inner-wall edges
  ctx.strokeStyle = fbHexA(c.glassShade, 0.38);
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(cx - innerR, bodyTop + 4);
  ctx.lineTo(cx - innerR, bodyBottom);
  ctx.moveTo(cx + innerR, bodyTop + 4);
  ctx.lineTo(cx + innerR, bodyBottom);
  ctx.stroke();

  // Bright vertical highlight on the front-left
  const hiGrad = ctx.createLinearGradient(cx - outerR + 4, 0, cx - outerR + 14, 0);
  hiGrad.addColorStop(0, fbHexA("#FFFFFF", 0.55));
  hiGrad.addColorStop(1, fbHexA("#FFFFFF", 0));
  ctx.fillStyle = hiGrad;
  ctx.fillRect(cx - outerR + 3, bodyTop + 18, 10, tubeH - 32);

  // Soft right-side shading inside the wall
  const shGrad = ctx.createLinearGradient(cx + outerR - 14, 0, cx + outerR - 2, 0);
  shGrad.addColorStop(0, fbHexA(c.glassShade, 0));
  shGrad.addColorStop(1, fbHexA(c.glassShade, 0.45));
  ctx.fillStyle = shGrad;
  ctx.fillRect(cx + outerR - 14, bodyTop + 18, 12, tubeH - 32);

  // ── OPEN MOUTH ──
  // Clear glass opening — no dark interior. Just a faint glass tint inside
  // the inner ellipse, then the rim donut on top.
  ctx.fillStyle = fbHexA(c.glass, 0.22);
  ctx.beginPath();
  ctx.ellipse(cx, bodyTop + 1, innerR, rimYRInner, 0, 0, FB_TAU);
  ctx.fill();

  // Glass thickness ring (rim donut) — the visible top of the wall.
  // Lighter on the front-left where light hits, darker on far-right.
  const rimGrad = ctx.createLinearGradient(
    cx - outerR, bodyTop, cx + outerR, bodyTop
  );
  rimGrad.addColorStop(0, fbHexA(c.glassRim || "#FFFFFF", 0.85));
  rimGrad.addColorStop(0.45, fbHexA(c.glass, 0.7));
  rimGrad.addColorStop(1, fbHexA(c.glassShade, 0.85));
  ctx.fillStyle = rimGrad;
  ctx.beginPath();
  ctx.ellipse(cx, bodyTop, outerR, rimYR, 0, 0, FB_TAU);
  ctx.ellipse(cx, bodyTop + 1, innerR, rimYRInner, 0, 0, FB_TAU, true);
  ctx.fill("evenodd");

  // Bright crisp highlight on the front lip of the OUTER rim
  ctx.strokeStyle = fbHexA("#FFFFFF", 0.9);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.ellipse(cx, bodyTop, outerR, rimYR, 0, Math.PI * 0.05, Math.PI * 0.95);
  ctx.stroke();

  // Inner-rim subtle highlight (back lip catches a touch of light)
  ctx.strokeStyle = fbHexA("#FFFFFF", 0.4);
  ctx.lineWidth = 0.8;
  ctx.beginPath();
  ctx.ellipse(cx, bodyTop + 1, innerR, rimYRInner, 0, Math.PI * 1.10, Math.PI * 1.90);
  ctx.stroke();

  // Tiny specular dot on the front-left of the rim
  ctx.fillStyle = fbHexA("#FFFFFF", 0.95);
  ctx.beginPath();
  ctx.ellipse(cx - outerR * 0.55, bodyTop + rimYR * 0.6, 3, 1.2, -0.4, 0, FB_TAU);
  ctx.fill();

  // ── BOTTOM RETOUCH ──
  // Contact shadow where the glass meets the base, plus a subtle bottom
  // ellipse to imply the inside floor and ground the cylinder.
  ctx.fillStyle = fbHexA("#000000", 0.28);
  ctx.beginPath();
  ctx.ellipse(cx, bodyBottom - 1, innerR, 4, 0, 0, FB_TAU);
  ctx.fill();
  // Faint floor highlight inside
  ctx.fillStyle = fbHexA(c.glassRim || "#FFFFFF", 0.18);
  ctx.beginPath();
  ctx.ellipse(cx, bodyBottom - 3, innerR - 4, 2.5, 0, Math.PI, FB_TAU);
  ctx.fill();
  // Bottom outer rim line (where wall meets base) — thin dark stroke for definition
  ctx.strokeStyle = fbHexA(c.glassShade, 0.65);
  ctx.lineWidth = 1.2;
  ctx.beginPath();
  ctx.ellipse(cx, bodyBottom, outerR, 5, 0, 0, FB_TAU);
  ctx.stroke();
}

function drawStreaks(ctx, cx, floorY, streaks, c) {
  ctx.strokeStyle = fbHexA(c.flow, 0.55);
  ctx.lineCap = "round";
  for (const st of streaks) {
    const alpha = Math.min(1, st.life / st.maxLife) * 0.55;
    ctx.strokeStyle = fbHexA(c.flow, alpha);
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    const x = cx + st.x;
    const y = floorY - st.y;
    ctx.moveTo(x, y);
    ctx.lineTo(x + st.vx * 0.4, y + st.len);
    ctx.stroke();
  }
}

function drawBall(ctx, x, y, r, angle, c) {
  // Drop shadow on tube floor — only when low
  // (handled implicitly by tube clip; skip a separate shadow)

  // Ball body — radial gradient for sphere look
  const grad = ctx.createRadialGradient(
    x - r * 0.35, y - r * 0.35, r * 0.15,
    x, y, r
  );
  grad.addColorStop(0, c.ballHi);
  grad.addColorStop(0.45, c.ball);
  grad.addColorStop(1, c.ballShade);
  ctx.fillStyle = grad;
  ctx.beginPath();
  ctx.arc(x, y, r, 0, FB_TAU);
  ctx.fill();

  // Equator stripe — rotates with ball, gives a sense of spin
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(angle);
  ctx.strokeStyle = fbHexA("#000000", 0.15);
  ctx.lineWidth = 1.3;
  ctx.beginPath();
  ctx.ellipse(0, 0, r * 0.85, r * 0.18, 0, 0, FB_TAU);
  ctx.stroke();
  // Small mark to make the spin readable
  ctx.fillStyle = fbHexA("#000000", 0.22);
  ctx.beginPath();
  ctx.arc(r * 0.55, 0, 2.2, 0, FB_TAU);
  ctx.fill();
  ctx.restore();

  // Specular highlight
  ctx.fillStyle = fbHexA("#FFFFFF", 0.55);
  ctx.beginPath();
  ctx.ellipse(x - r * 0.4, y - r * 0.45, r * 0.28, r * 0.18, -0.5, 0, FB_TAU);
  ctx.fill();
}

function fbHexA(hex, a) {
  const h = hex.replace("#", "");
  const r = parseInt(h.slice(0, 2), 16);
  const g = parseInt(h.slice(2, 4), 16);
  const b = parseInt(h.slice(4, 6), 16);
  return `rgba(${r},${g},${b},${a})`;
}

window.FloatBall = FloatBall;
