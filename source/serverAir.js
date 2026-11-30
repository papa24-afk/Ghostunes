// Air transfer: grab what's playing on one device, drop it on another (PC <-> PC, PC <-> phone,
// phone <-> phone). The grabbing device posts its song here; while it's "in the air" (up to HOLD_MS)
// any device can drop it: the dropping device plays it, then the source fades out.
//
// The held song is shared with the other Ghosttunes PCs on the Wi-Fi (serverPeers), so you can grab
// from one PC and drop on another, or on a phone connected to either. When it lands, the PC where it
// was grabbed is told, and it stops the source.
import crypto from 'crypto';
import dgram from 'dgram';
import os from 'os';
import { sanitizeSnapshot } from './serverHandoff.js';

export const HOLD_MS = 10_000;

/** id -> item. item: { id, snapshot, stampedAt, from: {deviceId, name, type}, origin: null | {host, port}, status, expiresAt, to } */
const items = new Map();
let current = null; // id of the song in the air right now

const now = () => Date.now();

function live() {
  const it = current && items.get(current);
  if (!it) return null;
  if (it.status === 'held' && now() > it.expiresAt) { it.status = 'expired'; current = null; return null; }
  return it.status === 'held' ? it : null;
}

/** Where the song is right now: position moved on by how long it's been in the air (it keeps playing at the source). */
function positionNow(it) {
  const s = it.snapshot;
  return s.isPlaying ? s.position + (now() - it.stampedAt) / 1000 : s.position;
}

function publicItem(it) {
  if (!it) return null;
  return {
    id: it.id, status: it.status, from: it.from, to: it.to || null,
    expiresInMs: Math.max(0, it.expiresAt - now()),
    snapshot: { ...it.snapshot, position: positionNow(it) },
  };
}

function prune() {
  for (const [id, it] of items) if (now() - it.expiresAt > 60_000) items.delete(id);
}

/**
 * @param app express app
 * @param hooks
 *   stopSource(from)      stop the music on a device of this PC (pc or one of its phones) once it landed elsewhere
 *   notifyDevices(event)  tell this PC's app and phones that something was grabbed / landed / fell back
 *   peers()               other PCs: [{host, port}]
 */
export function registerAirRoutes(app, { stopSource = () => {}, notifyDevices = () => {}, peers = async () => [], warm = () => {} } = {}) {
  const forward = async (path, body) => {
    const list = await peers().catch(() => []);
    await Promise.all(list.map((p) => fetch(`http://${p.host}:${p.port}${path}`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal: AbortSignal.timeout(2500),
    }).catch(() => null)));
  };

  // What's in the air right now (null = nothing).
  app.get('/api/air', (req, res) => res.json({ held: publicItem(live()) }));

  // Status of one grab (the source polls this: held -> taken / expired / cancelled).
  app.get('/api/air/:id', (req, res) => {
    const it = items.get(req.params.id);
    if (!it) return res.status(404).json({ error: 'not_found' });
    if (it.status === 'held' && now() > it.expiresAt) { it.status = 'expired'; if (current === it.id) current = null; }
    res.json(publicItem(it));
  });

  // A device grabbed its song.
  app.post('/api/air/grab', async (req, res) => {
    prune();
    const snapshot = sanitizeSnapshot(req.body?.snapshot);
    if (!snapshot) return res.status(400).json({ error: 'invalid_snapshot' });
    const deviceId = String(req.body?.deviceId || 'pc').toLowerCase().slice(0, 40);
    // A phone sends its own id (it already told the Wi-Fi with it), so everyone counts it once.
    const given = String(req.body?.id || '');
    const it = {
      id: /^[\w-]{8,64}$/.test(given) ? given : crypto.randomUUID(),
      snapshot,
      stampedAt: now(),
      from: { deviceId, name: String(req.body?.name || 'Device').slice(0, 60), type: req.body?.type === 'phone' ? 'phone' : 'pc' },
      origin: null,
      status: 'held',
      expiresAt: now() + HOLD_MS,
    };
    // A newer grab replaces an older one still in the air.
    const old = live();
    if (old) old.status = 'cancelled';
    items.set(it.id, it);
    current = it.id;
    // Get the song ready here straight away, so wherever it's dropped it starts at once.
    warm(snapshot.track?.id);
    notifyDevices({ type: 'grabbed', item: publicItem(it) });
    res.json(publicItem(it));
    // Let the other PCs know, with where to report back to.
    const port = Number(req.socket.localPort);
    forward('/api/air/held', { item: { ...publicItem(it), stampedAt: it.stampedAt }, originPort: port });
    airSend({ t: 'air-grab', item: { ...publicItem(it), snapshot: trimForPacket(publicItem(it).snapshot) } });
  });

  // Another PC tells us about a song it has in the air.
  app.post('/api/air/held', (req, res) => {
    const src = req.body?.item;
    const snapshot = sanitizeSnapshot(src?.snapshot);
    if (!src?.id || !snapshot) return res.status(400).json({ error: 'invalid' });
    const host = String(req.socket.remoteAddress || '').replace(/^::ffff:/, '');
    const it = {
      id: String(src.id).slice(0, 64),
      snapshot,
      stampedAt: now(),
      from: { deviceId: String(src.from?.deviceId || 'pc'), name: String(src.from?.name || 'PC').slice(0, 60), type: src.from?.type === 'phone' ? 'phone' : 'pc' },
      origin: { host, port: Number(req.body?.originPort) || 3001 },
      status: 'held',
      expiresAt: now() + Math.min(HOLD_MS, Number(src.expiresInMs) || HOLD_MS),
    };
    items.set(it.id, it);
    current = it.id;
    warm(snapshot.track?.id);
    notifyDevices({ type: 'grabbed', item: publicItem(it) });
    res.json({ ok: true });
  });

  // A device saw your hand open: claim the song in the air with how big the hand looked; after a moment
  // the closest device wins. {win, item} (win with no item: nothing is in the air).
  app.post('/api/air/claim', async (req, res) => {
    const it = live() || (current && items.get(current)) || null;
    if (!it) return res.json({ win: true, item: null });
    const key = `${String(req.body?.deviceId || 'pc').slice(0, 40)}@${INSTANCE}`;
    const score = Math.max(0, Math.min(10, Number(req.body?.score) || 0));
    addClaim(it.id, key, score);
    airSend({ t: 'air-claim', id: it.id, key, score });
    await new Promise((r) => setTimeout(r, CLAIM_MS));
    const win = winner(it.id) === key;
    const deviceId = String(req.body?.deviceId || 'pc').toLowerCase().slice(0, 40);
    const mine = !it.origin && it.from.deviceId === deviceId;
    // {drop: true}: catch it in the same request when this device wins (one round-trip less).
    if (win && !mine && req.body?.drop && it.status === 'held') {
      it.status = 'landing';
      it.to = { deviceId, name: String(req.body?.name || '').slice(0, 60) };
      if (current === it.id) current = null;
      return res.json({ win, mine, item: { ...publicItem(it), status: 'landing' }, landing: true });
    }
    res.json({ win, item: publicItem(it), mine });
  });

  // A device opened its hand (or waved): take the song in the air. It plays it, then calls /landed.
  app.post('/api/air/drop', (req, res) => {
    const it = live();
    if (!it) return res.status(404).json({ error: 'nothing_in_the_air' });
    const deviceId = String(req.body?.deviceId || 'pc').toLowerCase().slice(0, 40);
    // Dropping it back where it came from = put it back (the source just keeps playing).
    if (!it.origin && it.from.deviceId === deviceId) {
      it.status = 'cancelled';
      current = null;
      notifyDevices({ type: 'returned', item: publicItem(it) });
      forward('/api/air/clear', { id: it.id });
      return res.json({ returned: true, item: publicItem(it) });
    }
    it.status = 'landing';
    it.to = { deviceId, name: String(req.body?.name || '').slice(0, 60) };
    current = null;
    res.json({ item: { ...publicItem(it), status: 'landing' } });
  });

  // The dropping device is playing it: stop the source (here, or on the PC it came from).
  app.post('/api/air/:id/landed', async (req, res) => {
    const it = items.get(req.params.id);
    if (!it) return res.status(404).json({ error: 'not_found' });
    it.status = 'taken';
    notifyDevices({ type: 'landed', item: publicItem(it) });
    airSend({ t: 'air-taken', id: it.id });
    if (it.origin?.udp) {
      airSend({ t: 'air-taken', id: it.id }, it.origin.udp, it.origin.udpPort);
    } else if (it.origin) {
      await fetch(`http://${it.origin.host}:${it.origin.port}/api/air/${encodeURIComponent(it.id)}/taken`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ to: it.to }), signal: AbortSignal.timeout(2500),
      }).catch(() => null);
    } else {
      stopSource(it.from);
      forward('/api/air/clear', { id: it.id });
    }
    res.json({ ok: true });
  });

  // From another PC: a song grabbed here landed there.
  app.post('/api/air/:id/taken', (req, res) => {
    const it = items.get(req.params.id);
    if (!it) return res.status(404).json({ error: 'not_found' });
    it.status = 'taken';
    it.to = req.body?.to || it.to;
    if (current === it.id) current = null;
    notifyDevices({ type: 'landed', item: publicItem(it) });
    stopSource(it.from);
    forward('/api/air/clear', { id: it.id });
    res.json({ ok: true });
  });

  // The source let go of it (or it landed somewhere): forget it.
  app.post('/api/air/clear', (req, res) => {
    const it = items.get(String(req.body?.id || ''));
    if (it && it.status === 'held') it.status = 'cancelled';
    if (current === req.body?.id) current = null;
    res.json({ ok: true });
  });

  app.post('/api/air/:id/cancel', (req, res) => {
    const it = items.get(req.params.id);
    if (!it) return res.status(404).json({ error: 'not_found' });
    if (it.status === 'held') it.status = 'cancelled';
    if (current === it.id) current = null;
    notifyDevices({ type: 'returned', item: publicItem(it) });
    forward('/api/air/clear', { id: it.id });
    res.json({ ok: true });
  });
}

export function _resetAirForTest() { items.clear(); current = null; }

// ---------------------------------------------------------------- straight over the Wi-Fi
// Phones also announce a grab to the whole network (UDP 3003), so two phones can pass a song with no
// PC in between, and this PC hears phones that aren't connected to it. Same messages both ways:
//   {t:'air-grab', item}  something was grabbed (snapshot trimmed to fit one packet)
//   {t:'air-taken', id}   it landed: the device that grabbed it stops
export const AIR_PORT = 3003;
let udp = null;

// ---------------------------------------------------------------- who caught it? (closest device wins)
// Two devices side by side can both see your hand open. Each one that does "claims" the song with how big
// your hand looks to its camera (closer = bigger), over the Wi-Fi; after CLAIM_MS the biggest wins
// (ties: the lower device id). Every device runs the same rule on the same claims, so they agree.
export const CLAIM_MS = 120;
/** This server, among all the Ghosttunes devices on the Wi-Fi (claims must never collide). */
const INSTANCE = crypto.randomUUID().slice(0, 8);
const claims = new Map(); // itemId -> Map(deviceKey -> { score, at })
function addClaim(itemId, key, score) {
  if (!claims.has(itemId)) claims.set(itemId, new Map());
  claims.get(itemId).set(key, { score: Number(score) || 0, at: Date.now() });
  if (claims.size > 50) claims.delete(claims.keys().next().value);
}
function winner(itemId) {
  const list = [...(claims.get(itemId) || new Map()).entries()].filter(([, c]) => Date.now() - c.at < 3000);
  list.sort((a, b) => b[1].score - a[1].score || (a[0] < b[0] ? -1 : 1));
  return list[0]?.[0] ?? null;
}
let airPort = AIR_PORT;

const broadcastAddrs = () => {
  const out = new Set(['255.255.255.255']);
  for (const list of Object.values(os.networkInterfaces())) for (const a of list || []) {
    if (a.family !== 'IPv4' || a.internal) continue;
    const ip = a.address.split('.').map(Number), m = a.netmask.split('.').map(Number);
    out.add(ip.map((b, i) => (b & m[i]) | (~m[i] & 255)).join('.'));
  }
  return [...out];
};

export function trimForPacket(snapshot) {
  const q = Array.isArray(snapshot.queue) ? snapshot.queue : [];
  const i = Math.max(0, snapshot.queueIndex || 0);
  const from = Math.max(0, i - 5);
  const slim = (t) => ({ id: t.id, title: t.title, artist: t.artist, album: t.album, thumbnail: t.thumbnail, duration: t.duration, durationSeconds: t.durationSeconds });
  return { ...snapshot, track: slim(snapshot.track), queue: q.slice(from, from + 30).map(slim), queueIndex: i - from };
}

export function airSend(msg, host, port = airPort) {
  if (!udp) return;
  const buf = Buffer.from(JSON.stringify(msg));
  for (const addr of host ? [host] : broadcastAddrs()) udp.send(buf, port, addr, () => {});
}

/** Listen for phones (and other PCs) announcing a grab / a landing on the Wi-Fi. */
export function startAirUdp({ notifyDevices = () => {}, stopSource = () => {}, warm = () => {}, port = AIR_PORT } = {}) {
  airPort = port;
  try {
    udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    udp.on('error', (e) => console.warn('[Air] UDP:', e.message));
    udp.on('message', (raw, rinfo) => {
      let msg;
      try { msg = JSON.parse(raw.toString('utf8')); } catch { return; }
      if (msg?.t === 'air-grab' && msg.item?.id && !items.has(msg.item.id)) {
        const snapshot = sanitizeSnapshot(msg.item.snapshot);
        if (!snapshot) return;
        const it = {
          id: String(msg.item.id).slice(0, 64),
          snapshot,
          stampedAt: now(),
          from: { deviceId: String(msg.item.from?.deviceId || 'phone'), name: String(msg.item.from?.name || 'Phone').slice(0, 60), type: msg.item.from?.type === 'pc' ? 'pc' : 'phone' },
          origin: { udp: rinfo.address, udpPort: rinfo.port },
          status: 'held',
          expiresAt: now() + Math.min(HOLD_MS, Number(msg.item.expiresInMs) || HOLD_MS),
        };
        items.set(it.id, it);
        current = it.id;
        warm(snapshot.track?.id);
        notifyDevices({ type: 'grabbed', item: publicItem(it) });
      } else if (msg?.t === 'air-np' && msg.id) {
        // Another device is playing this: get it ready here, so a drop on this PC starts at once.
        warm(String(msg.id));
      } else if (msg?.t === 'air-claim' && msg.id && msg.key) {
        addClaim(String(msg.id), String(msg.key), msg.score);
      } else if (msg?.t === 'air-taken' && msg.id) {
        const it = items.get(String(msg.id));
        if (!it || it.status === 'taken') return;
        it.status = 'taken';
        if (current === it.id) current = null;
        notifyDevices({ type: 'landed', item: publicItem(it) });
        if (!it.origin) stopSource(it.from); // grabbed here, landed on a phone that isn't connected to us
      }
    });
    udp.bind(port, '0.0.0.0', () => { try { udp.setBroadcast(true); } catch {} console.log(`[Air] Listening on UDP ${port}`); });
  } catch (e) {
    console.warn('[Air] UDP unavailable:', e.message);
  }
}
