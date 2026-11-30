// The hand model's runtime (MediaPipe WebAssembly) ships inside the app, so "Catch with your hand"
// works offline and no camera data or code fetch ever leaves the PC. Copies it from node_modules into
// public/mediapipe (served by the app's own server). Runs after install and before every build.
const fs = require('fs');
const path = require('path');

const from = path.join(__dirname, '..', 'node_modules', '@mediapipe', 'tasks-vision', 'wasm');
const to = path.join(__dirname, '..', 'public', 'mediapipe');
const FILES = ['vision_wasm_internal.js', 'vision_wasm_internal.wasm'];

function copy() {
  if (!fs.existsSync(from)) return 'missing';
  fs.mkdirSync(to, { recursive: true });
  for (const f of FILES) {
    const src = path.join(from, f);
    const dst = path.join(to, f);
    if (!fs.existsSync(dst) || fs.statSync(dst).size !== fs.statSync(src).size) fs.copyFileSync(src, dst);
  }
  return 'ok';
}

if (require.main === module) console.log(`[copy-mediapipe] ${copy()}`);
module.exports = { copy, FILES, to };
