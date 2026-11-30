// Simulated playback for the PC video panel's sync (src/utils/videoSync.ts), same scenarios as the
// phone's VideoSyncTest: positions arrive every 250 ms (up to 150 ms late), the video takes 3 s to start
// and freezes 1.2 s after every jump. It must lock on with very few jumps and then stay in step.
import assert from 'assert';
import { MusicClock, VideoSync } from '../src/utils/videoSync.ts';

function rng(seed) { let s = seed >>> 0; return () => ((s = (s * 1664525 + 1013904223) >>> 0) / 2 ** 32); }

function simulate(seconds, { offsetMs = 0, scrubAt = null, scrubTo = 0, seed = 1, seekCostMs = 1200, stallEveryMs = 0, stallMs = 0 } = {}) {
  const rand = rng(seed);
  const clock = new MusicClock();
  const sync = new VideoSync();
  let music = 0, now = 0, lastLock = 0;
  const video = { pos: offsetMs, frozenUntil: 3000, speed: 1 };
  let seeks = 0, maxDrift = 0, minSpeed = 1, maxSpeed = 1;
  const dt = 50;
  while (now < seconds * 1000) {
    now += dt;
    music += dt;
    if (scrubAt !== null && now === scrubAt) { music = scrubTo; lastLock = now; }
    if (stallEveryMs && now % stallEveryMs === 0) video.frozenUntil = Math.max(video.frozenUntil, now + stallMs);
    if (now >= video.frozenUntil) video.pos += dt * video.speed;
    if (now % 250 === 0) clock.report(Math.max(0, music - Math.floor(rand() * 150)), now, true);
    if (now % 500 === 0) {
      const a = sync.step(video.pos, clock.estimate(now, true) + offsetMs, now < video.frozenUntil, now);
      if (a.type === 'seek') { seeks++; video.pos = a.toMs; video.frozenUntil = now + seekCostMs; }
      if (a.type === 'speed') { video.speed = a.speed; minSpeed = Math.min(minSpeed, a.speed); maxSpeed = Math.max(maxSpeed, a.speed); }
    }
    if (now - lastLock > 20000) maxDrift = Math.max(maxDrift, Math.abs(music + offsetMs - video.pos));
  }
  return { seeks, maxDrift, minSpeed, maxSpeed };
}

for (let seed = 1; seed <= 20; seed++) {
  const r = simulate(180, { seed });
  assert(r.seeks <= 1, `seeks=${r.seeks} seed ${seed}`);
  assert(r.maxDrift < 250, `drift=${r.maxDrift} seed ${seed}`);
  assert(r.minSpeed >= 0.92 && r.maxSpeed <= 1.08, `speed ${r.minSpeed}..${r.maxSpeed}`);
}
const intro = simulate(180, { offsetMs: 8000 });
assert(intro.seeks <= 1 && intro.maxDrift < 250, JSON.stringify(intro));
const scrub = simulate(180, { scrubAt: 60000, scrubTo: 150000 });
assert(scrub.seeks <= 2 && scrub.maxDrift < 250, JSON.stringify(scrub));
const slow = simulate(180, { seekCostMs: 10000, stallEveryMs: 20000, stallMs: 3000 });
assert(slow.seeks <= 6, `slow network seeks=${slow.seeks}`);
console.log('PASS: PC video stays in step with the music (<=1 jump to lock on, <250 ms after, speed within 8%)');
