// "Catch with your hand" (PC webcam): fist/open from hand landmarks, grab-then-release timing, and the
// low-light boost. Pure logic only; the real camera and MediaPipe have to be tried by hand.
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const { transformSync } = require('esbuild');

const source = fs.readFileSync(path.join(__dirname, '../src/services/handGesture.ts'), 'utf8');
const { code } = transformSync(source, { loader: 'ts', format: 'cjs', target: 'node18' });
const mod = { exports: {} };
new Function('module', 'exports', 'require', code)(mod, mod.exports, require);
const { classifyHand, CatchDetector, CATCH, averageLuma, lightLevel, boostTable, applyTable, LIGHT } = mod.exports;

const ASPECT = 4 / 3;
let seed = 7;
const noise = (amp) => { seed = (seed * 1103515245 + 12345) % 2147483648; return ((seed / 2147483648) * 2 - 1) * amp; };

/**
 * A right hand, palm to the camera, fingers up, in "square" units (x already multiplied by the aspect).
 * curl 0 = open, 1 = fist. Then turned by [angle], scaled, and converted to MediaPipe's 0..1 coords.
 */
function hand({ curl = 0, angle = 0, scale = 1, cx = 0.66, cy = 0.5, fingersUp = [true, true, true, true], jitter = 0.004 } = {}) {
  const pts = [];
  pts[0] = [0, 0.3]; // wrist
  // thumb 1..4: out to the side (open) or across the palm (fist)
  const tx = curl ? 0.02 : -0.16;
  pts[1] = [-0.06, 0.22]; pts[2] = [-0.1, 0.15]; pts[3] = [tx * 0.8, 0.08]; pts[4] = [tx, 0.03];
  const xs = [-0.075, -0.025, 0.025, 0.075];
  [5, 9, 13, 17].forEach((mcp, i) => {
    const x = xs[i];
    const up = fingersUp[i] && !curl;
    pts[mcp] = [x, 0.1];
    if (up) {
      pts[mcp + 1] = [x * 1.1, 0.0];    // pip
      pts[mcp + 2] = [x * 1.15, -0.06]; // dip
      pts[mcp + 3] = [x * 1.2, -0.12];  // tip
    } else {
      // Curled toward the camera and back into the palm.
      pts[mcp + 1] = [x, 0.05];
      pts[mcp + 2] = [x, 0.1];
      pts[mcp + 3] = [x, 0.16];
    }
  });
  const c = Math.cos(angle), s = Math.sin(angle);
  return pts.map(([x, y]) => {
    const rx = (x * c - y * s) * scale, ry = (x * s + y * c) * scale;
    return { x: (cx + rx + noise(jitter)) / ASPECT, y: cy + ry + noise(jitter), z: 0 };
  });
}

const tests = [];
const test = (name, fn) => tests.push([name, fn]);

test('open hand and fist are told apart, however the hand is turned, near or far', () => {
  for (const angle of [0, 0.5, -0.8, Math.PI / 2, Math.PI]) {
    for (const scale of [0.6, 1, 1.6]) {
      assert.equal(classifyHand(hand({ curl: 0, angle, scale }), ASPECT), 'open', `open @${angle},${scale}`);
      assert.equal(classifyHand(hand({ curl: 1, angle, scale }), ASPECT), 'fist', `fist @${angle},${scale}`);
    }
  }
});

test('in-between hands (pointing, peace sign) are neither', () => {
  assert.equal(classifyHand(hand({ fingersUp: [true, false, false, false] }), ASPECT), 'unknown');
  assert.equal(classifyHand(hand({ fingersUp: [true, true, false, false] }), ASPECT), 'unknown');
  assert.equal(classifyHand(null), 'unknown');
  assert.equal(classifyHand(hand({ scale: 0.05, jitter: 0 }), ASPECT), 'unknown'); // a speck far away
});

/** Feeds poses at 12 fps: [pose, ms] segments. Returns the events (without 'none'). */
function play(segments, det = new CatchDetector(), start = 0) {
  const out = [];
  let t = start;
  for (const [pose, ms] of segments) {
    const end = t + ms;
    for (; t < end; t += 83) {
      const e = det.feed(pose, t);
      if (e !== 'none') out.push(e);
    }
  }
  return { events: out, t, det };
}

test('fist then open hand = catch', () => {
  assert.deepEqual(play([[null, 500], ['fist', 400], ['unknown', 160], ['open', 400], [null, 300]]).events, ['grab', 'catch']);
});

test('an open hand alone, or a fist alone, never catches', () => {
  assert.deepEqual(play([['open', 6000]]).events, []);
  assert.ok(!play([['fist', 6000]]).events.includes('catch'));
  assert.ok(!play([['fist', 6000], [null, 2000]]).events.includes('catch'));
});

test('too short: a fist under 150 ms or an open hand under 200 ms does nothing', () => {
  assert.deepEqual(play([['fist', 100], ['open', 1000]]).events, []);
  assert.ok(!play([['fist', 400], ['open', 160], ['unknown', 1600]]).events.includes('catch'));
});

test('opening more than 1.5 s after the fist does nothing', () => {
  const r = play([['fist', 400], ['unknown', 1700], ['open', 600]]);
  assert.ok(!r.events.includes('catch'), r.events.join());
});

test('a hand dropping out for a moment keeps the grab; gone longer ends it', () => {
  assert.deepEqual(play([['fist', 300], [null, 250], ['open', 400]]).events, ['grab', 'catch']);
  assert.deepEqual(play([['fist', 300], [null, 900], ['open', 400]]).events, ['grab', 'lost']);
});

test('4 s cooldown after a catch', () => {
  const once = [['fist', 300], ['open', 300]];
  const r1 = play([...once, ['unknown', 300], ...once]);
  assert.equal(r1.events.filter((e) => e === 'catch').length, 1);
  const r2 = play([...once, [null, CATCH.COOLDOWN_MS], ...once]);
  assert.equal(r2.events.filter((e) => e === 'catch').length, 2);
});

// ---- low light
function frame(level, w = 64, h = 48) {
  const d = new Uint8ClampedArray(w * h * 4);
  for (let i = 0; i < d.length; i += 4) {
    const v = Math.max(0, Math.min(255, level + noise(level * 0.4)));
    d[i] = d[i + 1] = d[i + 2] = v; d[i + 3] = 255;
  }
  return d;
}

test('brightness levels: ok, dim, too dark', () => {
  assert.equal(lightLevel(averageLuma(frame(140))), 'ok');
  assert.equal(lightLevel(averageLuma(frame(45))), 'dim');
  assert.equal(lightLevel(averageLuma(frame(6))), 'too-dark');
});

test('a dim frame is brightened to about normal, a bright one is left alone, order of shades kept', () => {
  assert.equal(boostTable(150), null);
  for (const level of [20, 40, 70]) {
    const f = frame(level);
    const before = averageLuma(f);
    applyTable(f, boostTable(before));
    const after = averageLuma(f);
    assert.ok(after > LIGHT.DIM && after < 200, `level ${level}: ${before.toFixed(0)} -> ${after.toFixed(0)}`);
  }
  const lut = boostTable(30);
  for (let v = 1; v < 256; v++) assert.ok(lut[v] >= lut[v - 1], 'keeps order');
});

// ---- air transfer: grab = open -> fist, drop = fist -> open
const { AirGestureDetector, palmCenter } = mod.exports;
function air(segments) {
  const det = new AirGestureDetector();
  const out = [];
  let t = 0;
  for (const [pose, ms] of segments) {
    const end = t + ms;
    for (; t < end; t += 83) { const e = det.feed(pose, t); if (e !== 'none') out.push(e); }
  }
  return out;
}

test('air: open hand closing into a fist = grab; a fist opening = drop', () => {
  assert.deepEqual(air([['open', 500], ['unknown', 120], ['fist', 500]]), ['grab']);
  assert.deepEqual(air([['fist', 500], ['unknown', 120], ['open', 500]]), ['release']);
});

test('air: carry your fist to another camera and open it there = drop', () => {
  // The second camera first sees the fist arrive, then the hand opens.
  assert.deepEqual(air([[null, 800], ['fist', 400], ['open', 400]]), ['release']);
});

test('air: a hand that just stays open or closed does nothing', () => {
  assert.deepEqual(air([['open', 8000]]), []);
  assert.deepEqual(air([['fist', 8000]]), []);
  assert.deepEqual(air([[null, 500], ['open', 3000], [null, 2000]]), []);
});

test('air: slow changes and flickers do nothing', () => {
  assert.deepEqual(air([['open', 500], ['unknown', 1300], ['fist', 500]]), [], 'open, then fist 1.3 s later');
  assert.deepEqual(air([['open', 500], ['fist', 80], ['open', 500]]), [], 'fist flicker');
  assert.deepEqual(air([['open', 50], ['fist', 500]]), [], 'open for a single frame does not count');
});

test('air: grab then let go right there = grab, then drop (put back)', () => {
  assert.deepEqual(air([['open', 400], ['fist', 1200], ['open', 400]]), ['grab', 'release']);
});

test('air: palm centre follows the hand', () => {
  const p = palmCenter(hand({ cx: 0.4, cy: 0.6, jitter: 0 }));
  assert.ok(Math.abs(p.x - (0.4 + 0.0) / ASPECT) < 0.05 && Math.abs(p.y - 0.75) < 0.1, JSON.stringify(p));
  assert.equal(palmCenter(null), null);
});

// ---- night vision
const { stackFrame, nightTable, glowStrength } = mod.exports;
/** A dark room (level ~bg) with a faintly lit hand-sized patch (bg + lift), plus camera noise. */
function darkScene(bg, lift, noiseAmp, w = 80, h = 60) {
  const d = new Uint8ClampedArray(w * h * 4);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const inHand = x > 30 && x < 50 && y > 15 && y < 45;
    const v = Math.max(0, Math.min(255, bg + (inHand ? lift : 0) + noise(noiseAmp)));
    const i = (y * w + x) * 4;
    d[i] = d[i + 1] = d[i + 2] = v; d[i + 3] = 255;
  }
  return d;
}
function regionStats(d, inHand, w = 80, h = 60) {
  let s = 0, s2 = 0, n = 0;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const hand = x > 30 && x < 50 && y > 15 && y < 45;
    if (hand !== inHand) continue;
    const v = d[(y * w + x) * 4]; s += v; s2 += v * v; n++;
  }
  const m = s / n; return { mean: m, sd: Math.sqrt(s2 / n - m * m) };
}

test('night vision: stacking frames cuts the noise, the hand stays', () => {
  const acc = new Float32Array(80 * 60 * 4);
  let first;
  for (let k = 0; k < 6; k++) {
    const f = darkScene(8, 10, 6);
    if (k === 0) { acc.set(f); first = f; } else stackFrame(acc, f, 0.5);
  }
  const stacked = Uint8ClampedArray.from(acc);
  const before = regionStats(first, false), after = regionStats(stacked, false);
  assert.ok(after.sd < before.sd * 0.7, `noise ${before.sd.toFixed(1)} -> ${after.sd.toFixed(1)}`);
  assert.ok(regionStats(stacked, true).mean - after.mean > 7, 'hand still brighter than the room');
});

test('night vision: a faint hand in a dark room becomes clearly visible', () => {
  const f = darkScene(6, 9, 2);
  const handBefore = regionStats(f, true).mean, roomBefore = regionStats(f, false).mean;
  const lut = nightTable(f);
  assert.ok(lut, 'dark frame gets a table');
  applyTable(f, lut);
  const hand = regionStats(f, true).mean, room = regionStats(f, false).mean;
  assert.ok(hand - room > 60, `hand vs room: ${(handBefore - roomBefore).toFixed(0)} -> ${(hand - room).toFixed(0)} levels apart`);
  assert.equal(nightTable(darkScene(150, 20, 4)), null, 'bright room: left alone');
});

test('night vision: the screen glow gets stronger as the room gets darker', () => {
  assert.equal(glowStrength(160), 0);
  assert.equal(glowStrength(5), 1);
  assert.ok(glowStrength(30) > glowStrength(70));
});

test('air: at 30 fps a grab or drop registers within a quarter second', () => {
  const det = new AirGestureDetector();
  let t = 0, grabAt = null, dropAt = null;
  for (; t < 400; t += 33) det.feed('open', t);
  const fistStart = t;
  for (; t < fistStart + 400; t += 33) if (det.feed('fist', t) === 'grab' && grabAt === null) grabAt = t - fistStart;
  const openStart = t;
  for (; t < openStart + 400; t += 33) if (det.feed('open', t) === 'release' && dropAt === null) dropAt = t - openStart;
  assert.ok(grabAt !== null && grabAt <= 150, `grab after ${grabAt} ms`);
  assert.ok(dropAt !== null && dropAt <= 150, `drop after ${dropAt} ms`);
});

// ---- camera wave (no hand recognition: dark rooms, poor cameras)
const { CameraWaveDetector, lumaGrid, WAVE } = mod.exports;
/** A 16x12 grid: room at [base] with camera grain, plus [cover] share of cells at [level]. */
function grid(base, grain, cover = 0, level = base) {
  const g = new Float32Array(16 * 12);
  const n = Math.round(g.length * cover);
  for (let k = 0; k < g.length; k++) g[k] = Math.max(0, (k < n ? level : base) + noise(grain));
  return g;
}
function cam(segments) {
  const d = new CameraWaveDetector();
  let t = 0, fired = 0;
  for (const [ms, make] of segments) {
    const end = t + ms;
    for (; t < end; t += 33) if (d.feed(make(), t)) fired++;
  }
  return fired;
}
const room = (b = 12, gr = 5) => () => grid(b, gr);
const near = (level, b = 12, gr = 5) => () => grid(b, gr, 0.75, level);

test('camera wave: two quick passes fire, in a dark grainy room (hand lit by the screen, or blocking it)', () => {
  assert.equal(cam([[600, room()], [150, near(70)], [250, room()], [150, near(70)], [600, room()]]), 1, 'lit hand');
  assert.equal(cam([[600, room(120, 6)], [150, near(25, 120, 6)], [250, room(120, 6)], [150, near(25, 120, 6)], [600, room(120, 6)]]), 1, 'shadow in a lit room');
});

test('camera wave: one pass, slow passes, grain or someone far away do nothing', () => {
  assert.equal(cam([[600, room()], [150, near(70)], [3000, room()]]), 0, 'one pass');
  assert.equal(cam([[600, room()], [1500, near(70)], [300, room()], [1500, near(70)], [600, room()]]), 0, 'slow');
  assert.equal(cam([[6000, room(10, 9)]]), 0, 'very grainy camera');
  assert.equal(cam([[600, room()], [400, () => grid(12, 5, 0.2, 80)], [300, room()], [400, () => grid(12, 5, 0.2, 80)], [600, room()]]), 0, 'small thing passing');
});

test('camera wave: the lights coming on is not a wave (it settles as the new normal)', () => {
  assert.equal(cam([[600, room(12)], [5000, room(140)], [600, room(140)], [150, near(40, 140)], [250, room(140)], [150, near(40, 140)], [600, room(140)]]), 1);
});

test('camera wave: cooldown, then works again; fires within a few frames of the second pass', () => {
  const pass = [[150, near(70)], [250, room()]];
  assert.equal(cam([[600, room()], ...pass, ...pass, ...pass, ...pass, [WAVE.COOLDOWN_MS, room()], ...pass, ...pass]), 2);
  const d = new CameraWaveDetector();
  let t = 0, firedAt = null;
  const feed = (ms, make) => { const end = t + ms; for (; t < end; t += 33) if (d.feed(make(), t) && firedAt === null) firedAt = t; };
  feed(600, room()); feed(150, near(70)); feed(250, room()); feed(150, near(70)); const passEnd = t; feed(300, room());
  assert.ok(firedAt !== null && firedAt - passEnd <= 250, `fired ${firedAt - passEnd} ms after the hand left`);
});

test('camera wave: grid from a real-size frame', () => {
  const W = 320, H = 240, d = new Uint8ClampedArray(W * H * 4).fill(50);
  const g = lumaGrid(d, W, H);
  assert.equal(g.length, 192);
  assert.ok(Math.abs(g[0] - 50) < 1);
});

// ---- simulated webcam: real-size frames, a hand sweeping past, auto-exposure, grain
function scene(seedBase, level) {
  // A room: smooth gradient + some objects (a "window" and a "shelf"), per-pixel RGBA.
  const W = 320, H = 240, d = new Uint8ClampedArray(W * H * 4);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    let v = level * (0.7 + 0.5 * (x / W)) + (x > 200 && x < 290 && y > 30 && y < 120 ? level * 0.8 : 0) + (y > 170 && y < 180 ? -level * 0.4 : 0);
    const i = (y * W + x) * 4; d[i] = v; d[i + 1] = v * 0.95; d[i + 2] = v * 0.9; d[i + 3] = 255;
  }
  return d;
}
/** One camera frame: the room, an optional hand (ellipse at cx,cy with radii rx,ry and brightness), exposure gain, grain. */
function camFrame(room, { hand = null, gain = 1, grain = 6 } = {}) {
  const W = 320, H = 240, d = new Uint8ClampedArray(room.length);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const i = (y * W + x) * 4;
    let r = room[i], g = room[i + 1], b = room[i + 2];
    if (hand) {
      const dx = (x - hand.cx) / hand.rx, dy = (y - hand.cy) / hand.ry;
      if (dx * dx + dy * dy < 1) { r = hand.level * 1.1; g = hand.level * 0.85; b = hand.level * 0.7; }
    }
    const n = noise(grain);
    d[i] = r * gain + n; d[i + 1] = g * gain + n; d[i + 2] = b * gain + n; d[i + 3] = 255;
  }
  return d;
}
/** Runs a timeline at 30 fps through lumaGrid + CameraWaveDetector; returns how many times it fired. */
function camRun(steps) {
  const det = new CameraWaveDetector();
  let t = 0, fired = 0;
  for (const make of steps) { if (det.feed(lumaGrid(make(), 320, 240), t)) fired++; t += 33; }
  return fired;
}
const still = (room, n, opts = {}) => Array.from({ length: n }, () => () => camFrame(room, opts));
/** A hand sweeping close past the lens: big, crosses the picture in [frames] frames; the camera's auto-exposure reacts. */
function sweep(room, { frames = 5, level = 60, dark = false } = {}) {
  return Array.from({ length: frames }, (_, k) => () => camFrame(room, {
    hand: { cx: -80 + (480 / (frames - 1)) * k, cy: 120, rx: 150, ry: 190, level },
    gain: dark ? 1.0 : 1 + 0.25 * Math.sin((Math.PI * k) / (frames - 1)), // auto-exposure brightening while covered
  }));
}

test('simulated webcam: two quick sweeps close past the lens fire (lit room, auto-exposure fighting it)', () => {
  const room = scene(1, 120);
  assert.equal(camRun([...still(room, 20), ...sweep(room), ...still(room, 8), ...sweep(room), ...still(room, 20)]), 1);
});

test('simulated webcam: in a dark room (hand lit by the screen glow, grainy picture)', () => {
  const room = scene(2, 10);
  assert.equal(camRun([...still(room, 20, { grain: 8 }), ...sweep(room, { level: 70, dark: true }), ...still(room, 8, { grain: 8 }), ...sweep(room, { level: 70, dark: true }), ...still(room, 20, { grain: 8 })]), 1);
});

test('simulated webcam: slower sweeps (8 frames) still count', () => {
  const room = scene(3, 110);
  assert.equal(camRun([...still(room, 20), ...sweep(room, { frames: 8 }), ...still(room, 10), ...sweep(room, { frames: 8 }), ...still(room, 20)]), 1);
});

test('simulated webcam: open hand / fist at arm\'s length, someone walking far away, lights on: no wave', () => {
  const room = scene(4, 120);
  // Hand at arm's length opening and closing (a medium blob changing size in place).
  const armsLength = [];
  for (let rep = 0; rep < 6; rep++) for (let k = 0; k < 10; k++) armsLength.push(() => camFrame(room, { hand: { cx: 160, cy: 130, rx: rep % 2 ? 38 : 52, ry: rep % 2 ? 42 : 60, level: 150 } }));
  assert.equal(camRun([...still(room, 20), ...armsLength, ...still(room, 20)]), 0, 'open/fist at arm\'s length');
  // Someone walking past far away (small figure crossing slowly), twice.
  const walk = () => Array.from({ length: 40 }, (_, k) => () => camFrame(room, { hand: { cx: k * 8, cy: 120, rx: 18, ry: 60, level: 40 } }));
  assert.equal(camRun([...still(room, 20), ...walk(), ...walk(), ...still(room, 20)]), 0, 'someone far away');
  // The lights come on (whole picture brighter, stays).
  const bright = scene(4, 220);
  assert.equal(camRun([...still(room, 30), ...still(bright, 120)]), 0, 'lights on');
});

test('simulated webcam: one sweep alone does nothing; a sweep repeated after 3 s does nothing', () => {
  const room = scene(5, 120);
  assert.equal(camRun([...still(room, 20), ...sweep(room), ...still(room, 90)]), 0);
  assert.equal(camRun([...still(room, 20), ...sweep(room), ...still(room, 90), ...sweep(room), ...still(room, 30)]), 0);
});

let failed = 0;
for (const [name, fn] of tests) {
  try { fn(); } catch (e) { failed++; console.error(`FAIL: ${name}\n  ${e.message}`); }
}
if (failed) process.exit(1);
console.log(`PASS: hand gestures (${tests.length} checks: fist/open at any angle, grab = open->fist, drop = fist->open, never from a still hand, low-light boost, night vision, camera wave, simulated webcam)`);
