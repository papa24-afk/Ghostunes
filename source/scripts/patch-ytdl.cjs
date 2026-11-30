// YouTube's player (since b485e332, Nov 2026) calls `addOnDisposeCallback` on objects the stream
// library's player sandbox doesn't provide, so loading the player fails ("Could not prepare player") and
// no song plays. It only registers clean-up work, so the sandbox gets a harmless empty one. Runs after
// every install (postinstall) and is checked by tests/ytdl-patch.cjs. Safe to run more than once.
const fs = require('fs');
const path = require('path');

const file = path.join(__dirname, '..', 'node_modules', '@distube', 'ytdl-core', 'dist', 'solver', 'worker.js');
const MARK = 'addOnDisposeCallback';
const ANCHOR = 'const SETUP = `\n';
const STUB = 'Object.defineProperty(Object.prototype, "addOnDisposeCallback", { value: function () {}, writable: true, configurable: true, enumerable: false });\n';

function patch() {
  if (!fs.existsSync(file)) return 'missing';
  const src = fs.readFileSync(file, 'utf8');
  if (src.includes(MARK)) return 'already';
  if (!src.includes(ANCHOR)) return 'anchor-not-found';
  fs.writeFileSync(file, src.replace(ANCHOR, ANCHOR + STUB));
  return 'patched';
}

if (require.main === module) {
  const result = patch();
  console.log(`[patch-ytdl] ${result}`);
  if (result === 'anchor-not-found') process.exitCode = 1;
}
module.exports = { patch, file, MARK };
