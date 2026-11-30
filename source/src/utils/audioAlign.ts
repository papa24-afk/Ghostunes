// Where does each part of a song sit inside its music video? Same method as the phone's AudioAlign.kt
// (checked on real songs: Loyal, Omo Ope, Calm Down, Blinding Lights): both sounds become a "notes"
// pattern (12 note strengths every 100 ms), the song is matched in 20 s pieces every 10 s against the
// video, and the chain of matches that fits together best is chosen (repeated choruses, edits, skits).

const HOP_MS = 100, FPS = 1000 / HOP_MS, RATE = 11025, N = 2048;
const PIECE_S = 20, STEP_S = 10, TOP_K = 6, JUMP_COST = 0.25, MAX_BEHIND_S = 30, EXTRA_AHEAD_S = 40;
const MIN_SCORE = 0.6, MIN_MARGIN = 0.08;

export interface Segment { songFrom: number; songTo: number; offset: number } // seconds
export interface SyncMap { segments: Segment[]; score: number; margin: number }

export function offsetAt(map: SyncMap, songTime: number): number {
  let seg = map.segments[0];
  for (const s of map.segments) if (songTime >= s.songFrom) seg = s;
  return seg.offset;
}

/** Which moment of the song this video moment is, or null in a part that isn't in the song (intro, skit). */
export function songAt(map: SyncMap, videoTime: number): number | null {
  for (const s of map.segments) {
    const t = videoTime - s.offset;
    if (t >= s.songFrom && t < s.songTo) return t;
  }
  return null;
}

function fft(re: Float32Array, im: Float32Array) {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) { [re[i], re[j]] = [re[j], re[i]]; [im[i], im[j]] = [im[j], im[i]]; }
  }
  for (let len = 2; len <= n; len <<= 1) {
    const ang = -2 * Math.PI / len, wr = Math.cos(ang), wi = Math.sin(ang);
    for (let i = 0; i < n; i += len) {
      let cr = 1, ci = 0;
      for (let k = 0; k < len / 2; k++) {
        const a = i + k, b = a + len / 2;
        const br = re[b] * cr - im[b] * ci, bi = re[b] * ci + im[b] * cr;
        re[b] = re[a] - br; im[b] = im[a] - bi; re[a] += br; im[a] += bi;
        const t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
      }
    }
  }
}

const binNote = (() => {
  const out = new Int8Array(N / 2).fill(-1);
  for (let b = 1; b < N / 2; b++) {
    const f = b * RATE / N;
    if (f >= 60 && f <= 2500) out[b] = ((Math.round(12 * Math.log2(f / 440)) % 12) + 12 + 9) % 12;
  }
  return out;
})();
const win = Float32Array.from({ length: N }, (_, i) => 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1)));

export function chroma(mono: Float32Array): Float32Array[] {
  const hop = Math.round(RATE * HOP_MS / 1000), frames: Float32Array[] = [];
  const re = new Float32Array(N), im = new Float32Array(N);
  for (let start = 0; start + N <= mono.length; start += hop) {
    for (let i = 0; i < N; i++) { re[i] = mono[start + i] * win[i]; im[i] = 0; }
    fft(re, im);
    const c = new Float32Array(12);
    for (let b = 1; b < N / 2; b++) if (binNote[b] >= 0) c[binNote[b]] += Math.sqrt(re[b] * re[b] + im[b] * im[b]);
    let mean = 0;
    for (let k = 0; k < 12; k++) { c[k] = Math.log(1 + 10 * c[k]); mean += c[k] / 12; }
    let norm = 0;
    for (let k = 0; k < 12; k++) { c[k] -= mean; norm += c[k] * c[k]; }
    norm = Math.sqrt(norm) || 1;
    for (let k = 0; k < 12; k++) c[k] /= norm;
    frames.push(c);
  }
  return frames;
}

/** Decode audio bytes to 11 kHz mono. */
export async function decodeMono(bytes: ArrayBuffer): Promise<Float32Array> {
  const buf = await new OfflineAudioContext(1, 1, 44100).decodeAudioData(bytes);
  const ctx = new OfflineAudioContext(1, Math.ceil(buf.duration * RATE), RATE);
  const src = ctx.createBufferSource();
  src.buffer = buf;
  src.connect(ctx.destination);
  src.start();
  return (await ctx.startRendering()).getChannelData(0);
}

export function map(song: Float32Array[], video: Float32Array[]): SyncMap | null {
  const len = PIECE_S * FPS, step = STEP_S * FPS;
  if (song.length < len || video.length < len) return null;
  const minOff = -MAX_BEHIND_S * FPS, maxOff = Math.max(0, video.length - song.length) + EXTRA_AHEAD_S * FPS;
  const pieces: { start: number; cands: { off: number; score: number }[] }[] = [];
  for (let start = 0; start + len <= song.length; start += step) {
    const scores: { off: number; score: number }[] = [];
    for (let off = minOff; off <= maxOff; off++) {
      const vs = start + off;
      if (vs < 0 || vs + len > video.length) continue;
      let sum = 0;
      for (let i = 0; i < len; i++) {
        const a = song[start + i], b = video[vs + i];
        let d = 0;
        for (let k = 0; k < 12; k++) d += a[k] * b[k];
        sum += d;
      }
      scores.push({ off, score: sum / len });
    }
    scores.sort((x, y) => y.score - x.score);
    const cands: { off: number; score: number }[] = [];
    for (const c of scores) { if (cands.length >= TOP_K) break; if (cands.every(x => Math.abs(x.off - c.off) > FPS)) cands.push(c); }
    if (!cands.length) return null;
    pieces.push({ start, cands });
  }
  const total = pieces.map(p => p.cands.map(() => -1e9));
  const from = pieces.map(p => p.cands.map(() => -1));
  pieces[0].cands.forEach((c, j) => { total[0][j] = c.score; });
  for (let i = 1; i < pieces.length; i++) pieces[i].cands.forEach((c, j) => pieces[i - 1].cands.forEach((pc, pj) => {
    const t = total[i - 1][pj] + c.score - (Math.abs(c.off - pc.off) > 2 ? JUMP_COST : 0);
    if (t > total[i][j]) { total[i][j] = t; from[i][j] = pj; }
  }));
  let j = total[total.length - 1].reduce((bi, x, i, a) => (x > a[bi] ? i : bi), 0);
  const chain: { off: number; score: number; margin: number }[] = [];
  for (let i = pieces.length - 1; i >= 0; i--) {
    const c = pieces[i].cands[j];
    const runner = pieces[i].cands.find(x => Math.abs(x.off - c.off) > FPS)?.score ?? 0;
    chain.unshift({ off: c.off, score: c.score, margin: c.score - runner });
    j = from[i][j] < 0 ? 0 : from[i][j];
  }
  const score = chain.reduce((a, c) => a + c.score, 0) / chain.length;
  const margin = chain.reduce((a, c) => a + c.margin, 0) / chain.length;
  if (score < MIN_SCORE || margin < MIN_MARGIN) return null;
  // Runs of one offset; a short, unclear blip takes its neighbours' offset.
  const runs: { from: number; to: number; off: number; margins: number[] }[] = [];
  chain.forEach((c, i) => {
    const last = runs[runs.length - 1];
    if (last && Math.abs(last.off - c.off) <= 2) { last.to = i; last.margins.push(c.margin); } else runs.push({ from: i, to: i, off: c.off, margins: [c.margin] });
  });
  const clean: typeof runs = [];
  for (const r of runs) {
    const avg = r.margins.reduce((a, b) => a + b, 0) / r.margins.length;
    if (r.to - r.from < 2 && avg < 0.1 && runs.length > 1 && clean.length) clean[clean.length - 1].to = r.to;
    else if (clean.length && Math.abs(clean[clean.length - 1].off - r.off) <= 2) clean[clean.length - 1].to = r.to;
    else clean.push({ ...r });
  }
  const half = (PIECE_S - STEP_S) / 2;
  return {
    score, margin,
    segments: clean.map((r, i) => ({
      songFrom: i === 0 ? 0 : r.from * STEP_S + half,
      songTo: i === clean.length - 1 ? Number.MAX_SAFE_INTEGER : (r.to + 1) * STEP_S + half,
      offset: r.off / FPS,
    })),
  };
}

const known = new Map<string, SyncMap | null>();

/** Map a song onto its music video from their sound (low quality audio from the local server). */
export async function mapSongToVideo(songId: string, videoId: string, audioUrl: (id: string) => string): Promise<SyncMap | null> {
  const key = `${songId}>${videoId}`;
  if (known.has(key)) return known.get(key)!;
  try {
    const [a, b] = await Promise.all([songId, videoId].map(async id => {
      const res = await fetch(audioUrl(id));
      if (!res.ok) throw new Error(`audio ${res.status}`);
      return chroma(await decodeMono(await res.arrayBuffer()));
    }));
    const m = map(a, b);
    known.set(key, m);
    return m;
  } catch {
    return null;
  }
}
