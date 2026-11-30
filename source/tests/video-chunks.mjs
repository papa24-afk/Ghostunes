// Video pieces fetched several at a time (serverVideoChunks.js): exact bytes for any range, pieces
// downloaded side by side, kept for jumps, and a failed piece retried once.
import assert from 'assert';
import { createChunkFetcher, CHUNK } from '../serverVideoChunks.js';

const total = CHUNK * 7 + 12345;
const data = Buffer.alloc(total);
for (let i = 0; i < total; i++) data[i] = (i * 31 + 7) & 0xff;

let active = 0, maxActive = 0, calls = 0, failOnce = true;
const fetchPiece = async (from, to) => {
  calls++;
  active++; maxActive = Math.max(maxActive, active);
  await new Promise(r => setTimeout(r, 20));
  active--;
  if (from === CHUNK * 2 && failOnce) { failOnce = false; throw new Error('dropped'); }
  return data.subarray(from, to + 1);
};
const stream = createChunkFetcher(fetchPiece);

async function read(start, end) {
  const out = [];
  await stream('v', total, start, end, async (b) => { out.push(Buffer.from(b)); }, () => false);
  return Buffer.concat(out);
}

// Whole file, a range inside one piece, and a range across pieces: exact bytes.
assert((await read(0, total - 1)).equals(data), 'whole file');
assert((await read(100, 200)).equals(data.subarray(100, 201)), 'inside one piece');
assert((await read(CHUNK - 5, CHUNK * 3 + 9)).equals(data.subarray(CHUNK - 5, CHUNK * 3 + 10)), 'across pieces');
assert((await read(total - 3, total - 1)).equals(data.subarray(total - 3)), 'last bytes');
assert(maxActive >= 3, `pieces fetched side by side (max ${maxActive} at once)`);

// Jumping back re-uses pieces already fetched (no new downloads).
const before = calls;
await read(CHUNK, CHUNK * 2 - 1);
assert.equal(calls, before, 'kept pieces are reused');

// Closing stops early.
let wrote = 0;
await stream('w', total, 0, total - 1, async () => { wrote++; }, () => wrote >= 1);
assert.equal(wrote, 1, 'stops when the player goes away');
console.log(`PASS: video pieces are exact, fetched ${maxActive} at a time, reused on jumps, retried once`);
