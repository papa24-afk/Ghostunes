// The installer must carry every file the server loads (a missing one stops the server, so no song
// plays on a fresh PC). Follows the server's local imports and checks both packaging lists.
import assert from 'assert';
import fs from 'fs';
import path from 'path';

const root = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1')), '..');
const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'));
const files = new Set(pkg.build.files);
const unpack = new Set(pkg.build.asarUnpack);

const needed = new Set();
const visit = (file) => {
  if (needed.has(file)) return;
  needed.add(file);
  const src = fs.readFileSync(path.join(root, file), 'utf8');
  for (const m of src.matchAll(/(?:import[^'"]*from\s*|import\s*\(\s*|require\(\s*)['"]\.\/([^'"]+)['"]/g)) {
    const dep = m[1].endsWith('.js') || m[1].endsWith('.cjs') || m[1].endsWith('.cs') ? m[1] : `${m[1]}.js`;
    if (fs.existsSync(path.join(root, dep))) visit(dep);
  }
};
visit('server.js');
for (const f of needed) {
  assert(files.has(f), `${f} is loaded by the server but missing from build.files`);
  assert(unpack.has(f), `${f} is loaded by the server but missing from build.asarUnpack`);
}
console.log(`PASS: installer carries all ${needed.size} server files (${[...needed].join(', ')})`);

// The hand-catch model and its runtime are served by that same server (from next to server.js), so
// they must be unpacked too, or "Catch with your hand" can't start on an installed PC.
for (const f of ['dist/models/**', 'dist/mediapipe/**']) {
  assert(unpack.has(f), `${f} (hand-catch model) is missing from build.asarUnpack`);
}
console.log('PASS: hand-catch model and runtime are unpacked next to the server');
