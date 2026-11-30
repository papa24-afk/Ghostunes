// The stream library's player sandbox must carry the addOnDisposeCallback stand-in (scripts/patch-ytdl.cjs),
// or no song plays with YouTube's current player.
const assert = require('assert');
const fs = require('fs');
const { file, MARK } = require('../scripts/patch-ytdl.cjs');
assert(fs.readFileSync(file, 'utf8').includes(MARK), 'ytdl player sandbox is not patched: run node scripts/patch-ytdl.cjs');
console.log('PASS: stream library is patched for the current YouTube player');
