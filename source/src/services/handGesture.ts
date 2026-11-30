// "Catch with your hand": the pure parts (no camera, no MediaPipe), tested by tests/hand-catch.cjs.
//  - classifyHand: fist / open / unknown from MediaPipe's 21 hand landmarks.
//  - CatchDetector: a fist (grab) then an open hand (release) within 1.5 s = catch.
//  - Low light: measure a frame's brightness and brighten dim frames before the hand model sees them.

export interface Landmark { x: number; y: number; z?: number }
export type HandPose = 'fist' | 'open' | 'unknown';

// MediaPipe hand landmark indices.
const WRIST = 0;
const FINGERS = [
  { mcp: 5, pip: 6, tip: 8 },   // index
  { mcp: 9, pip: 10, tip: 12 }, // middle
  { mcp: 13, pip: 14, tip: 16 },// ring
  { mcp: 17, pip: 18, tip: 20 },// pinky
];

/**
 * Fist or open hand, from distances only (so it doesn't matter how the hand is turned).
 * For each finger, how far the tip is from the wrist compared with its knuckle: about 2x when the finger
 * is straight, about 1x or less when it's curled into the palm. [aspect] = frame width / height (the
 * landmarks are 0..1 in each direction).
 */
export function classifyHand(lm: Landmark[] | null | undefined, aspect = 4 / 3): HandPose {
  if (!lm || lm.length < 21) return 'unknown';
  // 3D when the model gives depth (z, same scale as x): a hand tilted toward the camera still reads right.
  const d = (a: number, b: number) =>
    Math.hypot((lm[a].x - lm[b].x) * aspect, lm[a].y - lm[b].y, ((lm[a].z ?? 0) - (lm[b].z ?? 0)) * aspect);
  const palm = d(WRIST, 9);
  if (!(palm > 0.02)) return 'unknown'; // too small / far away to judge
  let straight = 0;
  let curled = 0;
  for (const f of FINGERS) {
    const ratio = d(WRIST, f.tip) / Math.max(d(WRIST, f.mcp), 1e-6);
    const bent = d(WRIST, f.tip) < d(WRIST, f.pip);
    if (ratio > 1.45 && !bent) straight++;
    else if (ratio < 1.25 || bent) curled++;
  }
  // Forgiving: one finger may be hidden or half-bent (the thumb is left out: often behind the palm).
  if (straight >= 3 && curled === 0) return 'open';
  if (curled >= 3 && straight === 0) return 'fist';
  return 'unknown';
}

export type CatchEvent = 'none' | 'grab' | 'catch' | 'lost';

export const CATCH = {
  FIST_MS: 150,
  OPEN_MS: 200,
  RELEASE_WITHIN_MS: 1500,
  COOLDOWN_MS: 4000,
  /** A hand missing longer than this ends a grab (a frame or two can drop out). */
  MISSING_MS: 600,
};

/**
 * Grab then release. A fist held for FIST_MS arms it ("grab"); an open hand held for OPEN_MS within
 * RELEASE_WITHIN_MS of the fist ending fires ("catch"). An open hand alone or a fist alone never fires.
 * After a catch, COOLDOWN_MS of quiet.
 */
export class CatchDetector {
  private pose: HandPose | 'none' = 'none';
  private poseSince = 0;
  private grabbed = false;
  private fistEndedAt: number | null = null;
  private lastSeen = 0;
  private lastCatch = -Infinity;

  /** Feed one frame's pose (null = no hand in view). */
  feed(pose: HandPose | null, nowMs: number): CatchEvent {
    if (nowMs - this.lastCatch < CATCH.COOLDOWN_MS) { this.pose = 'none'; this.grabbed = false; return 'none'; }
    if (pose === null) {
      if (this.grabbed && nowMs - this.lastSeen > CATCH.MISSING_MS) { this.reset(); return 'lost'; }
      return 'none';
    }
    this.lastSeen = nowMs;
    if (pose !== this.pose) {
      if (this.pose === 'fist' && this.grabbed) this.fistEndedAt = nowMs;
      this.pose = pose;
      this.poseSince = nowMs;
    }
    const held = nowMs - this.poseSince;
    if (pose === 'fist') {
      this.fistEndedAt = null;
      if (!this.grabbed && held >= CATCH.FIST_MS) { this.grabbed = true; return 'grab'; }
      return 'none';
    }
    if (!this.grabbed) return 'none';
    const since = this.fistEndedAt ?? nowMs;
    if (nowMs - since > CATCH.RELEASE_WITHIN_MS) { this.reset(); return 'lost'; }
    if (pose === 'open' && held >= CATCH.OPEN_MS) {
      this.reset();
      this.lastCatch = nowMs;
      return 'catch';
    }
    return 'none';
  }

  get isGrabbed() { return this.grabbed; }

  reset() {
    this.grabbed = false;
    this.fistEndedAt = null;
    this.pose = 'none';
  }
}

// ---------------------------------------------------------------- low light

/** Average brightness 0..255 of RGBA pixels (samples every [step]th pixel). */
export function averageLuma(data: Uint8ClampedArray | Uint8Array, step = 4): number {
  let sum = 0;
  let n = 0;
  for (let i = 0; i < data.length; i += 4 * step) {
    sum += 0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2];
    n++;
  }
  return n ? sum / n : 0;
}

export const LIGHT = {
  /** Below this the frame is brightened. */
  DIM: 90,
  /** Below this there's too little to work with ("too dark"). */
  TOO_DARK: 14,
  /** Brightness the boost aims for. */
  TARGET: 125,
  /** Below this, show the soft white glow at the screen edges (it lights the hand). */
  GLOW: 55,
};

export type LightLevel = 'ok' | 'dim' | 'too-dark';

export function lightLevel(luma: number): LightLevel {
  if (luma < LIGHT.TOO_DARK) return 'too-dark';
  if (luma < LIGHT.DIM) return 'dim';
  return 'ok';
}

/**
 * A 256-entry lookup table that brightens a dim frame: a gamma curve that maps the frame's average to
 * about TARGET, then a little gain. null when the frame is bright enough already.
 */
export function boostTable(luma: number): Uint8ClampedArray | null {
  if (luma >= LIGHT.DIM) return null;
  const m = Math.max(luma, 2) / 255;
  const gamma = Math.max(0.25, Math.min(1, Math.log(LIGHT.TARGET / 255) / Math.log(m)));
  const gain = luma < 40 ? 1.15 : 1.05;
  const lut = new Uint8ClampedArray(256);
  for (let v = 0; v < 256; v++) lut[v] = Math.round(255 * Math.pow(v / 255, gamma) * gain);
  return lut;
}

/** Applies [lut] to the RGB of RGBA pixels in place. */
export function applyTable(data: Uint8ClampedArray, lut: Uint8ClampedArray) {
  for (let i = 0; i < data.length; i += 4) {
    data[i] = lut[data[i]];
    data[i + 1] = lut[data[i + 1]];
    data[i + 2] = lut[data[i + 2]];
  }
}

// ---------------------------------------------------------------- air transfer

/** Middle of the palm (0..1 in the camera picture), for moving the song card with your hand. */
export function palmCenter(lm: Landmark[] | null | undefined): { x: number; y: number } | null {
  if (!lm || lm.length < 21) return null;
  const ids = [0, 5, 9, 13, 17];
  return { x: ids.reduce((s, i) => s + lm[i].x, 0) / ids.length, y: ids.reduce((s, i) => s + lm[i].y, 0) / ids.length };
}

export type AirEvent = 'none' | 'grab' | 'release';

export const AIR = {
  // About 3 camera frames each: quick, but a single flickering frame never counts.
  FIST_MS: 90,
  OPEN_MS: 110,
  /** Open -> fist must follow within this to be a grab. */
  GRAB_GAP_MS: 1000,
  /** Fist -> open must follow within this to be a drop. */
  RELEASE_GAP_MS: 1500,
  /** No hand for longer than this forgets the last pose. */
  MISSING_MS: 700,
  /** Quiet before the same gesture can repeat. */
  COOLDOWN_MS: 600,
};

/**
 * Grab = an open hand closing into a fist. Drop = a fist opening. Each pose has to be held a moment
 * (a flicker isn't a pose) and the change has to be quick. A hand that just stays open, or stays
 * closed, never does anything. Works with hand-overs between cameras: carry your fist from one
 * screen to another and open it there.
 */
export class AirGestureDetector {
  private pose: HandPose | 'none' = 'none';
  private since = 0;
  private stableFired = false;
  private frames = 0;
  /** The last pose that was held long enough, and when it ended (or is still going: lastSeen). */
  private last: { pose: HandPose; endedAt: number } | null = null;
  private lastSeen = -Infinity;
  private lastEvent = -Infinity;
  private lastType: AirEvent = 'none';

  feed(pose: HandPose | null, nowMs: number): AirEvent {
    if (pose === null) {
      if (nowMs - this.lastSeen > AIR.MISSING_MS) { this.last = null; this.pose = 'none'; }
      return 'none';
    }
    this.lastSeen = nowMs;
    if (pose !== this.pose) {
      if (this.stableFired && (this.pose === 'fist' || this.pose === 'open')) this.last = { pose: this.pose, endedAt: nowMs };
      this.pose = pose;
      this.since = nowMs;
      this.stableFired = false;
      this.frames = 0;
    }
    this.frames++;
    if (pose === 'unknown' || this.stableFired) return 'none';
    // Steady = seen in 2 frames in a row (fast on a quick camera), or held FIST_MS / OPEN_MS (slow camera).
    const need = pose === 'fist' ? AIR.FIST_MS : AIR.OPEN_MS;
    if (this.frames < 2 && nowMs - this.since < need) return 'none';
    this.stableFired = true;
    const prev = this.last;
    if (!prev) return 'none';
    const gap = this.since - prev.endedAt;
    let ev: AirEvent = 'none';
    if (pose === 'fist' && prev.pose === 'open' && gap <= AIR.GRAB_GAP_MS) ev = 'grab';
    if (pose === 'open' && prev.pose === 'fist' && gap <= AIR.RELEASE_GAP_MS) ev = 'release';
    // The quiet time only stops the same gesture repeating (a grab straight after a grab).
    if (ev === 'none' || (ev === this.lastType && nowMs - this.lastEvent < AIR.COOLDOWN_MS)) return 'none';
    this.lastEvent = nowMs;
    this.lastType = ev;
    return ev;
  }

  /** The pose being held right now (after it's been held long enough), or null. */
  get steadyPose(): HandPose | null {
    return this.stableFired && this.pose !== 'none' ? this.pose : null;
  }

  reset() { this.pose = 'none'; this.last = null; this.stableFired = false; }
}

// ---------------------------------------------------------------- night vision (dark room)

/**
 * Frame stacking: blends the new frame into a running average (in place, into [acc]). In the dark a
 * webcam's picture is mostly noise; averaging a few frames keeps what's really there (your hand) and
 * cancels the random speckle. [keep] = how much of the old average stays (0.5 ~ the last 2-3 frames,
 * still quick enough to follow a moving hand). Returns [acc].
 */
export function stackFrame(acc: Float32Array, frame: Uint8ClampedArray, keep = 0.5): Float32Array {
  const k = 1 - keep;
  for (let i = 0; i < frame.length; i++) acc[i] = acc[i] * keep + frame[i] * k;
  return acc;
}

/**
 * Contrast stretch for a dark frame: the darkest 2 % of pixels go to black and the brightest 1 % to
 * white, with a brightening curve in between. A faint hand lit only by the screen comes out clearly.
 * Returns a 256-entry lookup table, or null when the frame is bright enough already.
 */
export function nightTable(data: ArrayLike<number>, step = 4): Uint8ClampedArray | null {
  const hist = new Uint32Array(256);
  let n = 0;
  let sum = 0;
  for (let i = 0; i < data.length; i += 4 * step) {
    const y = Math.round(0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2]);
    hist[y]++;
    sum += y;
    n++;
  }
  if (!n) return null;
  const mean = sum / n;
  if (mean >= LIGHT.DIM) return null;
  let lo = 0, hi = 255, acc = 0;
  for (let v = 0; v < 256; v++) { acc += hist[v]; if (acc >= n * 0.02) { lo = v; break; } }
  acc = 0;
  for (let v = 255; v >= 0; v--) { acc += hist[v]; if (acc >= n * 0.01) { hi = v; break; } }
  if (hi - lo < 6) hi = lo + 6; // nearly black: don't blow noise up to full range
  const span = hi - lo;
  // Where the average lands after stretching, and the curve that lifts it to about TARGET.
  const m = Math.min(0.95, Math.max(0.02, (mean - lo) / span));
  const gamma = Math.max(0.3, Math.min(1, Math.log(LIGHT.TARGET / 255) / Math.log(m)));
  const lut = new Uint8ClampedArray(256);
  for (let v = 0; v < 256; v++) {
    const t = Math.min(1, Math.max(0, (v - lo) / span));
    lut[v] = Math.round(255 * Math.pow(t, gamma));
  }
  return lut;
}

/** Detail in a frame: brightness levels between its darkest 2 % and brightest 1 % (0 = flat black). */
export function frameSpan(data: ArrayLike<number>, step = 4): number {
  const hist = new Uint32Array(256);
  let n = 0;
  for (let i = 0; i < data.length; i += 4 * step) { hist[Math.round(0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2])]++; n++; }
  let lo = 0, hi = 255, acc = 0;
  for (let v = 0; v < 256; v++) { acc += hist[v]; if (acc >= n * 0.02) { lo = v; break; } }
  acc = 0;
  for (let v = 255; v >= 0; v--) { acc += hist[v]; if (acc >= n * 0.01) { hi = v; break; } }
  return hi - lo;
}

/** How strong the screen glow should be (0 = off .. 1 = brightest), from the room's brightness. */
export function glowStrength(luma: number): number {
  if (luma >= LIGHT.GLOW + 40) return 0;
  if (luma <= LIGHT.TOO_DARK) return 1;
  return Math.min(1, Math.max(0, (LIGHT.GLOW + 40 - luma) / (LIGHT.GLOW + 40 - LIGHT.TOO_DARK)));
}

// ---------------------------------------------------------------- camera wave (dark rooms, poor cameras)

/**
 * The picture as a coarse grid of brightness (cols x rows), e.g. 16x12. Cheap, and noise mostly averages
 * out, so it works with grainy cameras and in the dark.
 */
export function lumaGrid(data: ArrayLike<number>, width: number, height: number, cols = 16, rows = 12): Float32Array {
  const grid = new Float32Array(cols * rows);
  const counts = new Uint16Array(cols * rows);
  for (let y = 0; y < height; y += 2) {
    const gy = Math.min(rows - 1, Math.floor((y / height) * rows));
    for (let x = 0; x < width; x += 2) {
      const gx = Math.min(cols - 1, Math.floor((x / width) * cols));
      const i = (y * width + x) * 4;
      grid[gy * cols + gx] += 0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2];
      counts[gy * cols + gx]++;
    }
  }
  for (let k = 0; k < grid.length; k++) grid[k] /= Math.max(1, counts[k]);
  return grid;
}

export const WAVE = {
  /** A cell has "changed" when it differs from the calm picture by this much (or this fraction). */
  CELL_DIFF: 18,
  CELL_FRAC: 0.28,
  /** Covered = at least this share of the picture differs from the calm room. */
  COVER_SHARE: 0.3,
  /** Or moving: at least this share changed since the last frame (a hand sweeping close past the lens).
   *  Measured on a laptop webcam: open/fist at arm's length moves up to ~19 % between frames. */
  MOTION_CELL: 10,
  MOTION_SHARE: 0.3,
  /** Bursts closer than this are one pass (a sweep moves in, then out). */
  GAP_MS: 180,
  /** One pass lasts this long. */
  MIN_COVER_MS: 30,
  MAX_COVER_MS: 900,
  /** Two passes within this. */
  WINDOW_MS: 2000,
  /** After firing. */
  COOLDOWN_MS: 2500,
};

/**
 * "Wave twice close in front of the camera" without recognising a hand at all: when a hand sweeps
 * 10-20 cm past the lens, much of the picture moves between frames or differs from the calm room (it
 * blocks the room, or catches the screen's light). Two quick passes fire. Works with poor cameras and
 * in the dark, and reacts within a frame or two. The calm picture slowly follows the room.
 */
export class CameraWaveDetector {
  private calm: Float32Array | null = null;
  private prev: Float32Array | null = null;
  private inPass = false;
  private passStart = 0;
  private lastActive = 0;
  private firstWaveAt: number | null = null;
  private lastFire = -Infinity;
  /** Share of the picture changed (vs calm, or vs last frame, the larger) in the last frame. */
  lastShare = 0;

  feed(grid: Float32Array, nowMs: number): boolean {
    if (!this.calm || !this.prev) { this.calm = Float32Array.from(grid); this.prev = Float32Array.from(grid); return false; }
    let changed = 0;
    let moved = 0;
    for (let k = 0; k < grid.length; k++) {
      const c = this.calm[k];
      const d = Math.abs(grid[k] - c);
      if (d > WAVE.CELL_DIFF || d > Math.max(8, c * WAVE.CELL_FRAC)) changed++;
      const m = Math.abs(grid[k] - this.prev[k]);
      if (m > WAVE.MOTION_CELL && m > this.prev[k] * 0.12) moved++;
    }
    this.prev.set(grid);
    const coverShare = changed / grid.length;
    const motionShare = moved / grid.length;
    this.lastShare = Math.max(coverShare, motionShare);
    const active = coverShare >= WAVE.COVER_SHARE || motionShare >= WAVE.MOTION_SHARE;
    // The calm picture adapts only while nothing is in front.
    if (coverShare < WAVE.COVER_SHARE) for (let k = 0; k < grid.length; k++) this.calm[k] = this.calm[k] * 0.9 + grid[k] * 0.1;

    if (active) {
      if (!this.inPass) { this.inPass = true; this.passStart = nowMs; }
      this.lastActive = nowMs;
      // Covered for ages (sitting very close, camera blocked, lights changed): not a wave; relearn.
      if (nowMs - this.passStart > WAVE.MAX_COVER_MS * 3) { this.calm = Float32Array.from(grid); this.inPass = false; this.firstWaveAt = null; }
      return false;
    }
    if (!this.inPass || nowMs - this.lastActive < WAVE.GAP_MS) return false;
    // A pass just ended.
    this.inPass = false;
    const held = this.lastActive - this.passStart;
    if (held < WAVE.MIN_COVER_MS - 33 || held > WAVE.MAX_COVER_MS) { this.firstWaveAt = null; return false; }
    if (nowMs - this.lastFire < WAVE.COOLDOWN_MS) return false;
    if (this.firstWaveAt !== null && nowMs - this.firstWaveAt <= WAVE.WINDOW_MS + WAVE.GAP_MS) {
      this.firstWaveAt = null;
      this.lastFire = nowMs;
      return true;
    }
    this.firstWaveAt = this.passStart;
    return false;
  }

  reset() { this.calm = null; this.prev = null; this.inPass = false; this.firstWaveAt = null; }
}
