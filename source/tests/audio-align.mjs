// The PC's song ↔ music-video matcher (src/utils/audioAlign.ts) on the real songs decoded earlier
// (Loyal, Omo Ope, Calm Down, Blinding Lights): must give the browser-checked answers. Skipped when the
// decoded audio isn't on this PC.
import assert from 'assert';
import fs from 'fs';
import path from 'path';
import { chroma, map, offsetAt } from '../src/utils/audioAlign.ts';

const dir = process.env.PCM_DIR || 'C:/Users/Ghost/AppData/Local/Temp/soundpairs/pcm';
if (!fs.existsSync(path.join(dir, 'song0.f32'))) {
  console.log('SKIP: real-song audio not on this PC');
  process.exit(0);
}
const load = (name) => { const b = fs.readFileSync(path.join(dir, name)); return new Float32Array(b.buffer, b.byteOffset, b.byteLength / 4); };
const expected = { 0: [[60, 2.4], [200, 2.4]], 1: [[60, 33.9], [150, 33.9]], 2: [[60, 0.1], [200, 0.1]], 3: [[60, 22.7], [170, 25.3]] };
for (const [n, checks] of Object.entries(expected)) {
  const t0 = Date.now();
  const m = map(chroma(load(`song${n}.f32`)), chroma(load(`video${n}.f32`)));
  assert(m, `song${n} matched`);
  for (const [at, off] of checks) assert(Math.abs(offsetAt(m, at) - off) < 0.25, `song${n} at ${at}s: ${offsetAt(m, at)} vs ${off}`);
  console.log(`  song${n}: ${m.segments.map(s => `+${s.offset}s from ${s.songFrom}s`).join(', ')} (${Date.now() - t0} ms)`);
}
console.log('PASS: PC matcher gives the same answers on the real songs');
