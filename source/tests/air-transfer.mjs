// Air transfer protocol: grab on one device, drop on another, in every direction, across two PCs.
// Runs two real servers (PC A and PC B) on this machine that know each other as peers.
import assert from 'assert';
import express from 'express';

const track = { id: 'fJ9rUzIMcZQ', title: 'Bohemian Rhapsody', artist: 'Queen', thumbnail: 'https://i.ytimg.com/vi/fJ9rUzIMcZQ/hqdefault.jpg' };
const snap = (position = 60) => ({ track, queue: [track], queueIndex: 0, position, isPlaying: true, deviceName: 'x' });

// Both "PCs" share the module's state in one process, so each gets its own copy of the module.
async function makePc(name) {
  const mod = await import(`../serverAir.js?pc=${name}`);
  const app = express();
  app.use(express.json());
  const log = { stopped: [], events: [] };
  const pc = { name, log, peers: [] };
  mod.registerAirRoutes(app, {
    stopSource: (from) => log.stopped.push(from.deviceId),
    notifyDevices: (ev) => log.events.push(ev.type),
    peers: async () => pc.peers,
  });
  await new Promise((r) => { pc.server = app.listen(0, '127.0.0.1', r); });
  pc.port = pc.server.address().port;
  pc.url = `http://127.0.0.1:${pc.port}`;
  return pc;
}

const post = async (pc, path, body = {}) => {
  const r = await fetch(pc.url + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json() };
};
const get = async (pc, path) => (await fetch(pc.url + path)).json();
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

const A = await makePc('A');
const B = await makePc('B');
A.peers = [{ host: '127.0.0.1', port: B.port }];
B.peers = [{ host: '127.0.0.1', port: A.port }];

const tests = [];
const test = (name, fn) => tests.push([name, fn]);

test('nothing in the air: a drop does nothing', async () => {
  const r = await post(A, '/api/air/drop', { deviceId: 'pc' });
  assert.equal(r.status, 404);
});

test('phone -> phone (same PC): grab, drop, the drop plays it a bit further on, the source stops', async () => {
  const g = await post(A, '/api/air/grab', { deviceId: 'aaaa1111', name: 'Phone 1', type: 'phone', snapshot: snap(60) });
  assert.equal(g.status, 200);
  assert.equal((await get(A, '/api/air')).held.from.name, 'Phone 1');
  await wait(300);
  const d = await post(A, '/api/air/drop', { deviceId: 'bbbb2222', name: 'Phone 2' });
  assert.equal(d.status, 200);
  assert.ok(d.body.item.snapshot.position >= 60.25 && d.body.item.snapshot.position < 61, `position ${d.body.item.snapshot.position}`);
  assert.equal((await get(A, '/api/air')).held, null, 'taken out of the air');
  await post(A, `/api/air/${g.body.id}/landed`);
  assert.deepEqual(A.log.stopped, ['aaaa1111']);
  assert.equal((await get(A, `/api/air/${g.body.id}`)).status, 'taken');
});

test('dropping it back on the same device puts it back (nothing stops)', async () => {
  A.log.stopped.length = 0;
  const g = await post(A, '/api/air/grab', { deviceId: 'pc', name: 'PC A', type: 'pc', snapshot: snap() });
  const d = await post(A, '/api/air/drop', { deviceId: 'pc' });
  assert.equal(d.body.returned, true);
  assert.equal((await get(A, `/api/air/${g.body.id}`)).status, 'cancelled');
  assert.deepEqual(A.log.stopped, []);
});

test('PC -> PC: grab on PC A, drop on PC B; PC A stops', async () => {
  A.log.stopped.length = 0;
  const g = await post(A, '/api/air/grab', { deviceId: 'pc', name: 'PC A', type: 'pc', snapshot: snap(10) });
  await wait(150); // passed on to B
  const onB = (await get(B, '/api/air')).held;
  assert.ok(onB, 'B knows it is in the air');
  assert.equal(onB.from.name, 'PC A');
  const d = await post(B, '/api/air/drop', { deviceId: 'pc', name: 'PC B' });
  assert.equal(d.status, 200, 'PC B can drop it (not treated as "back where it came from")');
  await post(B, `/api/air/${g.body.id}/landed`);
  await wait(100);
  assert.deepEqual(A.log.stopped, ['pc'], 'PC A was told to stop');
  assert.equal((await get(A, `/api/air/${g.body.id}`)).status, 'taken');
  assert.equal((await get(A, '/api/air')).held, null);
});

test('phone on PC A -> phone on PC B', async () => {
  A.log.stopped.length = 0;
  const g = await post(A, '/api/air/grab', { deviceId: 'cccc3333', name: 'Phone on A', type: 'phone', snapshot: snap() });
  await wait(150);
  const d = await post(B, '/api/air/drop', { deviceId: 'dddd4444', name: 'Phone on B' });
  assert.equal(d.status, 200);
  await post(B, `/api/air/${g.body.id}/landed`);
  await wait(100);
  assert.deepEqual(A.log.stopped, ['cccc3333']);
});

test('PC -> phone and phone -> PC', async () => {
  A.log.stopped.length = 0;
  let g = await post(A, '/api/air/grab', { deviceId: 'pc', name: 'PC A', type: 'pc', snapshot: snap() });
  await post(A, '/api/air/drop', { deviceId: 'eeee5555', name: 'Phone' });
  await post(A, `/api/air/${g.body.id}/landed`);
  g = await post(A, '/api/air/grab', { deviceId: 'eeee5555', name: 'Phone', type: 'phone', snapshot: snap() });
  await post(A, '/api/air/drop', { deviceId: 'pc', name: 'PC A' });
  await post(A, `/api/air/${g.body.id}/landed`);
  assert.deepEqual(A.log.stopped, ['pc', 'eeee5555']);
});

test('a newer grab replaces one still in the air; a grab expires on its own', async () => {
  const g1 = await post(A, '/api/air/grab', { deviceId: 'pc', name: 'PC A', snapshot: snap() });
  const g2 = await post(A, '/api/air/grab', { deviceId: 'ffff6666', name: 'Phone', type: 'phone', snapshot: snap() });
  assert.equal((await get(A, `/api/air/${g1.body.id}`)).status, 'cancelled');
  assert.equal((await get(A, '/api/air')).held.id, g2.body.id);
  await post(A, `/api/air/${g2.body.id}/cancel`);
  // Expiry: a song passed on with only 80 ms left.
  await post(B, '/api/air/held', { item: { id: 'short', from: { deviceId: 'pc', name: 'X' }, snapshot: snap(), expiresInMs: 80 }, originPort: A.port });
  assert.ok((await get(B, '/api/air')).held);
  await wait(150);
  assert.equal((await get(B, '/api/air')).held, null);
});

test('phone -> PC straight over the Wi-Fi (phone not connected to this PC): the phone hears it landed', async () => {
  const mod = await import('../serverAir.js?pc=udp');
  const dgram = await import('dgram');
  const app = express(); app.use(express.json());
  const stopped = [];
  mod.registerAirRoutes(app, { stopSource: (f) => stopped.push(f.deviceId), peers: async () => [] });
  mod.startAirUdp({ port: 31303 });
  const srv = await new Promise((r) => { const s = app.listen(0, '127.0.0.1', () => r(s)); });
  const C = { url: `http://127.0.0.1:${srv.address().port}` };
  const phone = dgram.createSocket('udp4');
  const heard = [];
  phone.on('message', (m) => heard.push(JSON.parse(m.toString())));
  await new Promise((r) => phone.bind(0, '127.0.0.1', r));
  await wait(150);
  const item = { id: 'udp-1', from: { deviceId: 'phone9999', name: 'Phone 9', type: 'phone' }, snapshot: snap(30), expiresInMs: 10000 };
  phone.send(JSON.stringify({ t: 'air-grab', item }), 31303, '127.0.0.1');
  await wait(200);
  const held = (await get(C, '/api/air')).held;
  assert.ok(held && held.id === 'udp-1', 'the PC heard the grab');
  const d = await post(C, '/api/air/drop', { deviceId: 'pc', name: 'PC' });
  assert.equal(d.status, 200);
  await post(C, '/api/air/udp-1/landed');
  await wait(200);
  assert.ok(heard.some((m) => m.t === 'air-taken' && m.id === 'udp-1'), `phone heard: ${JSON.stringify(heard)}`);
  phone.close(); srv.close();
});

test('two PCs both see the hand open: the closer one (bigger hand) catches it, both agree', async () => {
  const modA = await import('../serverAir.js?pc=claimA');
  const modB = await import('../serverAir.js?pc=claimB');
  const mk = async (mod) => {
    const app = express(); app.use(express.json());
    const pc = { peers: [] };
    mod.registerAirRoutes(app, { peers: async () => pc.peers });
    await new Promise((r) => { pc.server = app.listen(0, '127.0.0.1', r); });
    pc.url = `http://127.0.0.1:${pc.server.address().port}`;
    return pc;
  };
  const X = await mk(modA), Y = await mk(modB);
  X.peers = [{ host: '127.0.0.1', port: Y.server.address().port }];
  Y.peers = [{ host: '127.0.0.1', port: X.server.address().port }];
  modA.startAirUdp({ port: 31306 });
  modB.startAirUdp({ port: 31306 });
  await wait(200);
  const g = await post(X, '/api/air/grab', { deviceId: 'pc', name: 'PC X', type: 'pc', snapshot: snap() });
  await wait(200);
  // The hand opens in front of PC Y (close: big), PC X sees it too (far: small).
  const [cx, cy] = await Promise.all([
    post(X, '/api/air/claim', { deviceId: 'pc', score: 0.25 }),
    post(Y, '/api/air/claim', { deviceId: 'pc', score: 0.6 }),
  ]);
  assert.equal(cx.body.win, false, 'PC X (far) must not put it back');
  assert.equal(cy.body.win, true, 'PC Y (close) catches it');
  assert.equal(cx.body.item.id, g.body.id);
  // And the other way round: closer to X now = put back.
  const g2 = await post(X, '/api/air/grab', { deviceId: 'pc', name: 'PC X', type: 'pc', snapshot: snap() });
  await wait(200);
  const [dx, dy] = await Promise.all([
    post(X, '/api/air/claim', { deviceId: 'pc', score: 0.7 }),
    post(Y, '/api/air/claim', { deviceId: 'pc', score: 0.2 }),
  ]);
  assert.equal(dx.body.win, true); assert.equal(dx.body.mine, true, 'X wins and it is its own song: put back');
  assert.equal(dy.body.win, false);
  X.server.close(); Y.server.close();
});

let failed = 0;
for (const [name, fn] of tests) {
  try { await fn(); } catch (e) { failed++; console.error(`FAIL: ${name}\n  ${e.message}`); }
}
A.server.close(); B.server.close();
if (failed) process.exit(1);
console.log(`PASS: air transfer (${tests.length} checks: phone->phone, PC->PC across two PCs, PC<->phone, put back, expiry)`);
process.exit(0);
