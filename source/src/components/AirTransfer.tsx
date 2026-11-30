import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { getApiUrl } from '../utils/api';
import { HandoffSnapshot } from '../services/handoffService';
import { AirCameraState, HandFrame, useAirCamera } from '../services/handGestureService';

/**
 * Air transfer on the PC (Huawei-style): close your open hand into a fist in front of the screen and the
 * screen itself lifts off into your hand and follows it; carry it to another PC or phone and open your
 * hand there to drop it. A song carried here from another device rides in your fist until you open it,
 * then lands and fills the screen. No labels: the motion says it.
 */

interface AirItem {
  id: string;
  status: string;
  from: { deviceId: string; name: string; type: 'pc' | 'phone' };
  snapshot: HandoffSnapshot & { isPlaying: boolean };
}

type Mode = 'idle' | 'lift' | 'away' | 'return' | 'carry' | 'land';

const post = (path: string, body: unknown) =>
  fetch(getApiUrl(path), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });

const wait = (ms: number) => new Promise(r => setTimeout(r, ms));

/** The camera's field is narrower than the screen: stretch the palm out so a small move goes far. */
const toScreen = (p: { x: number; y: number }) => ({
  x: Math.min(1.1, Math.max(-0.1, 0.5 + (p.x - 0.5) * 1.7)) * window.innerWidth,
  y: Math.min(1.1, Math.max(-0.1, 0.5 + (p.y - 0.5) * 1.6)) * window.innerHeight,
});

export function AirTransfer({
  enabled,
  pcName,
  getLocalSnapshot,
  pullFromPlaying,
  onCamera,
}: {
  enabled: boolean;
  pcName: string;
  /** What this PC is playing right now, or null. */
  getLocalSnapshot: () => (HandoffSnapshot & { isPlaying?: boolean }) | null;
  /** Nothing in the air and nothing playing here: bring here what plays elsewhere (returns its art). */
  pullFromPlaying: () => Promise<string | null>;
  onCamera: (s: AirCameraState) => void;
}) {
  const [mode, setMode] = useState<Mode>('idle');
  /** Id of a song grabbed on another device and still in the air (shown waiting at the top). */
  const [incoming, setIncoming] = useState<string | null>(null);
  const [image, setImage] = useState<{ src: string; full: boolean } | null>(null);
  const modeRef = useRef<Mode>('idle');
  modeRef.current = mode;
  const cardRef = useRef<HTMLDivElement>(null);
  const shadeRef = useRef<HTMLDivElement>(null);
  const rippleRef = useRef<HTMLDivElement>(null);
  const overlayRef = useRef<HTMLDivElement>(null);

  // Motion: the card eases toward a target every animation frame.
  const pose = useRef({ x: 0, y: 0, s: 1, rx: 0, ry: 0, o: 0, blur: 0 });
  const target = useRef({ x: 0, y: 0, s: 1, rx: 0, ry: 0, o: 0, blur: 0, ease: 0.2 });
  const palm = useRef<{ x: number; y: number } | null>(null);
  const lastPalm = useRef<{ x: number; y: number; t: number } | null>(null);
  const velocity = useRef({ x: 0, y: 0 });
  const palmLostAt = useRef(0);
  const mine = useRef<{ id: string } | null>(null);
  const elsewhere = useRef<AirItem | null>(null);
  const pullArmedUntil = useRef(0);
  const leftAt = useRef<{ x: number; y: number }>({ x: 0, y: -1 });

  // ---- what's in the air (from another device), checked every second while the camera is on
  useEffect(() => {
    if (!enabled) return;
    let stop = false;
    const poll = async () => {
      try {
        const data = await (await fetch(getApiUrl('/api/air'))).json();
        if (stop) return;
        const held: AirItem | null = data.held;
        elsewhere.current = held && held.id !== mine.current?.id ? held : null;
        setIncoming(elsewhere.current ? elsewhere.current.id : null);
      } catch {}
    };
    poll();
    const t = window.setInterval(poll, 150); // local server: cheap, and a grab shows up here at once
    return () => { stop = true; window.clearInterval(t); };
  }, [enabled]);

  // (A song grabbed elsewhere is NOT shown here until your fist carries it in front of this screen.)

  // Back to normal: the app fills the window again, untouched.
  const resetScreen = () => {
    const root = document.getElementById('root');
    if (root) for (const k of ['transform', 'opacity', 'borderRadius', 'overflow', 'boxShadow', 'filter', 'transformOrigin', 'transition'] as const) root.style[k] = '';
    document.body.style.background = '';
  };
  useEffect(() => { if (mode === 'idle') resetScreen(); }, [mode]);
  useEffect(() => () => resetScreen(), []);

  /** A burst of light from (or into) your palm. */
  const burst = (x: number, y: number, outward = true) => {
    const host = overlayRef.current;
    if (!host) return;
    for (let i = 0; i < 18; i++) {
      const d = document.createElement('div');
      const a = (Math.PI * 2 * i) / 18 + Math.random() * 0.3;
      const dist = 90 + Math.random() * 140;
      const size = 3 + Math.random() * 5;
      d.style.cssText = `position:absolute;left:${x}px;top:${y}px;width:${size}px;height:${size}px;border-radius:50%;background:${i % 3 ? '#ff8aa0' : '#fff'};box-shadow:0 0 12px #e0536c;pointer-events:none`;
      host.appendChild(d);
      const far = `translate(${Math.cos(a) * dist}px,${Math.sin(a) * dist}px) scale(.3)`;
      const near = 'translate(-50%,-50%) scale(1.1)';
      const anim = d.animate(outward ? [{ transform: near, opacity: 1 }, { transform: far, opacity: 0 }] : [{ transform: far, opacity: 0.2 }, { transform: near, opacity: 1, offset: 0.85 }, { transform: near, opacity: 0 }],
        { duration: 380 + Math.random() * 160, easing: 'cubic-bezier(.15,.8,.25,1)' });
      anim.onfinish = () => d.remove();
    }
  };

  /** A flash of light filling the screen from a point (the song landing). */
  const flash = (x: number, y: number) => {
    const host = overlayRef.current;
    if (!host) return;
    const f = document.createElement('div');
    f.style.cssText = `position:absolute;inset:0;pointer-events:none;background:radial-gradient(circle at ${x}px ${y}px, rgba(255,255,255,.95), rgba(255,138,160,.55) 18%, rgba(224,83,108,.18) 42%, transparent 70%)`;
    host.appendChild(f);
    const anim = f.animate([{ opacity: 0 }, { opacity: 1, offset: 0.25 }, { opacity: 0 }], { duration: 420, easing: 'ease-out' });
    anim.onfinish = () => f.remove();
  };

  // ---- the animation loop
  useEffect(() => {
    if (mode === 'idle') return;
    // A timer, not requestAnimationFrame: that one stops whenever the window is partly covered.
    const step = () => {
      const p = pose.current, t = target.current, k = t.ease;
      p.x += (t.x - p.x) * k; p.y += (t.y - p.y) * k; p.s += (t.s - p.s) * k;
      p.rx += (t.rx - p.rx) * k; p.ry += (t.ry - p.ry) * k; p.o += (t.o - p.o) * k; p.blur += (t.blur - p.blur) * k;
      const screenMode = modeRef.current === 'lift' || modeRef.current === 'away' || modeRef.current === 'return';
      // Lifting this PC's own screen: the real app shrinks into your hand (no picture of it: instant).
      const root = screenMode ? document.getElementById('root') : null;
      if (root) {
        root.style.transformOrigin = '50% 50%';
        root.style.transform = `translate3d(${p.x - window.innerWidth / 2}px, ${p.y - window.innerHeight / 2}px, 0) perspective(1600px) rotateX(${p.rx}deg) rotateY(${p.ry}deg) scale(${p.s})`;
        root.style.opacity = String(p.o);
        root.style.borderRadius = p.s > 0.97 ? '0px' : `${Math.round(26 / Math.max(p.s, 0.15))}px`;
        root.style.overflow = 'hidden';
        root.style.boxShadow = p.s > 0.97 ? 'none' : `0 0 0 ${Math.round(2 / Math.max(p.s, 0.15))}px rgba(255,255,255,.25), 0 0 ${Math.round(120 / Math.max(p.s, 0.15))}px rgba(224,83,108,.55)`;
        root.style.filter = p.blur > 0.3 ? `blur(${p.blur}px)` : 'none';
      }
      const el = screenMode ? null : cardRef.current;
      if (el) {
        el.style.transform = `translate3d(${p.x - window.innerWidth / 2}px, ${p.y - window.innerHeight / 2}px, 0) perspective(1400px) rotateX(${p.rx}deg) rotateY(${p.ry}deg) scale(${p.s})`;
        el.style.opacity = String(p.o);
        el.style.filter = p.blur > 0.3 ? `blur(${p.blur}px)` : 'none';
        el.style.borderRadius = p.s > 0.97 ? "0px" : `${Math.round(30 / Math.max(p.s, 0.15))}px`;
      }
      if (shadeRef.current) shadeRef.current.style.opacity = screenMode ? '0' : String(Math.min(0.55, (1 - Math.min(p.s, 1)) * 1.2) * p.o);
    };
    step();
    const timer = window.setInterval(step, 16);
    return () => window.clearInterval(timer);
  }, [mode]);

  // Follow the hand (lift / carry): the card sits in your palm, tilting as you move.
  const follow = () => {
    const pm = palm.current;
    if (!pm) return;
    const s = toScreen(pm);
    const t = target.current;
    t.x = s.x; t.y = s.y; t.ease = Math.max(t.ease, 0.4); // stick to the hand
    t.ry = Math.max(-28, Math.min(28, velocity.current.x * 0.035));
    t.rx = Math.max(-20, Math.min(20, -velocity.current.y * 0.03)) + 8;
  };

  const ripple = (x: number, y: number) => {
    const r = rippleRef.current;
    if (!r) return;
    r.style.left = `${x}px`;
    r.style.top = `${y}px`;
    r.style.animation = 'none';
    void r.offsetWidth;
    r.style.animation = 'gtAirRipple 750ms cubic-bezier(.2,.7,.2,1) forwards';
  };

  const setTarget = (v: Partial<typeof target.current>) => Object.assign(target.current, v);
  const jump = (v: Partial<typeof pose.current>) => Object.assign(pose.current, v);

  // ---- the source: this PC's screen lifts off into your hand
  const lift = async () => {
    const snap = getLocalSnapshot();
    if (!snap) return false;
    // The whole screen shrinks into your fist at once (the server hears about it in parallel).
    const at = palm.current ? toScreen(palm.current) : { x: window.innerWidth / 2, y: window.innerHeight / 2 };
    document.body.style.background = `radial-gradient(circle at ${at.x}px ${at.y}px, #3a1220 0%, #0a0a0c 55%, #000 100%)`;
    jump({ x: window.innerWidth / 2, y: window.innerHeight / 2, s: 1, rx: 0, ry: 0, o: 1, blur: 0 });
    setTarget({ x: at.x, y: at.y, s: 0.26, rx: 10, ry: 0, o: 1, blur: 0, ease: 0.42 });
    setMode('lift');
    burst(at.x, at.y, false); // light gets sucked into your palm
    const res = await post('/api/air/grab', { deviceId: 'pc', name: pcName, type: 'pc', snapshot: { ...snap, isPlaying: true } }).catch(() => null);
    if (!res?.ok) { setTarget({ o: 0, ease: 0.3 }); window.setTimeout(() => setMode('idle'), 250); return false; }
    const item = await res.json();
    mine.current = { id: item.id };
    // Wait for it to land somewhere, or fall back.
    (async () => {
      for (;;) {
        await wait(250);
        if (mine.current?.id !== item.id) return;
        const st = await fetch(getApiUrl(`/api/air/${item.id}`)).then(r => r.json()).catch(() => null);
        if (!st || st.status === 'held' || st.status === 'landing') continue;
        mine.current = null;
        if (st.status === 'taken') { // it landed elsewhere: the music fades out here (release event)
          if (modeRef.current !== 'idle') { setTarget({ o: 0, ease: 0.3 }); await wait(250); }
          setMode('idle');
        } else {
          comeBack();
        }
        return;
      }
    })();
    return true;
  };

  // Let go of it here, or nobody caught it: the screen drops back into place.
  const comeBack = () => {
    const W = window.innerWidth, H = window.innerHeight;
    if (modeRef.current === 'idle' || modeRef.current === 'away') jump({ x: W / 2 + leftAt.current.x * W * 0.8, y: H / 2 + leftAt.current.y * H * 0.8, s: 0.22, rx: 10, ry: 0, o: 1, blur: 4 });
    // The screen drops back out of your hand and fills the window again.
    setTarget({ x: W / 2, y: H / 2, s: 1, rx: 0, ry: 0, o: 1, blur: 0, ease: 0.35 });
    setMode('return');
    window.setTimeout(() => { if (modeRef.current === 'return') setMode('idle'); }, 380);
  };

  // ---- the target: open your hand here and it lands
  const landAnimation = (item: AirItem, at: { x: number; y: number } | null) => {
    const W = window.innerWidth, H = window.innerHeight;
    const from = at ? toScreen(at) : { x: W / 2, y: H * 0.45 };
    setImage({ src: item.snapshot.track.thumbnail || '', full: false });
    if (modeRef.current !== 'carry') jump({ x: from.x, y: from.y, s: 0.4, rx: 10, ry: 0, o: 1, blur: 0 });
    // Out of your hand it bursts into the screen: light, a ring, and the cover blowing up to fill it.
    const cardSize = Math.min(H * 0.46, 520);
    setTarget({ x: W / 2, y: H / 2, s: (Math.max(W, H) / cardSize) * 1.15, rx: 0, ry: 0, o: 0, blur: 10, ease: 0.28 });
    setMode('land');
    flash(from.x, from.y);
    burst(from.x, from.y, true);
    ripple(from.x, from.y);
    window.setTimeout(() => { if (modeRef.current === 'land') setMode('idle'); }, 360);
  };

  const land = async (item: AirItem, at: { x: number; y: number } | null, animated = false) => {
    if (!animated) landAnimation(item, at);
    // Play it here, then tell the source to stop.
    (window as any).__ghosttunesAirDropAt = Date.now();
    const pushed = await post('/api/handoff/push', { snapshot: item.snapshot }).then(r => r.json()).catch(() => null);
    if (!pushed?.id) return;
    for (let i = 0; i < 150; i++) {
      await wait(100); // the source stops the moment this PC is playing
      const st = await fetch(getApiUrl(`/api/handoff/${pushed.id}`)).then(r => r.json()).catch(() => null);
      if (st?.status === 'playing') { await post(`/api/air/${item.id}/landed`, {}); return; }
      if (st?.status === 'failed') return;
    }
  };

  const onGesture = async (event: 'grab' | 'release' | 'wave', frame: HandFrame) => {
    // Waved twice in front of the camera (works in the dark / with a poor camera): playing here = send it
    // into the air; not playing = catch what's in the air (or bring over what plays elsewhere).
    if (event === 'wave') {
      if (getLocalSnapshot()?.isPlaying && modeRef.current === 'idle') { await lift(); return; }
      pullArmedUntil.current = Date.now() + 3000;
      event = 'release';
    }
    if (event === 'grab') {
      const snap = getLocalSnapshot();
      if (snap?.isPlaying && modeRef.current === 'idle') { await lift(); return; }
      // Nothing playing here: reaching for whatever plays elsewhere.
      pullArmedUntil.current = Date.now() + 3000;
      return;
    }
    // The song in your fist bursts into the screen the instant your hand opens.
    const carrying = modeRef.current === 'carry' && elsewhere.current;
    // Instantly the song swells in your opening hand; the full burst follows once this device has won.
    if (carrying) setTarget({ s: 0.62, o: 1, ease: 0.5 });
    // If another device also saw your hand open, the closest one (bigger hand) wins; catch it in the same go.
    const claim = await post('/api/air/claim', { deviceId: 'pc', name: pcName, score: frame.size ?? 0.15, drop: true }).then(r => r.json()).catch(() => null);
    if (claim?.item && !claim.win) {
      // Another device is closer: it catches the song; here it just slips away.
      if (carrying) { setTarget({ o: 0, s: 0.3, blur: 6, ease: 0.4 }); window.setTimeout(() => { if (modeRef.current === 'carry') setMode('idle'); }, 200); }
      return;
    }
    if (claim?.landing && claim.item) { elsewhere.current = null; await land(claim.item, frame.palm); return; }
    const m = modeRef.current;
    if (mine.current && (m === 'lift' || m === 'away' || m === 'idle')) {
      const id = mine.current.id;
      mine.current = null;
      await post('/api/air/drop', { deviceId: 'pc', name: pcName }).catch(() => null);
      await post(`/api/air/${id}/cancel`, {}).catch(() => null);
      comeBack();
      return;
    }
    const res = await post('/api/air/drop', { deviceId: 'pc', name: pcName }).catch(() => null);
    if (res?.ok) {
      const data = await res.json();
      if (data.item && !data.returned) { elsewhere.current = null; await land(data.item, frame.palm); return; }
    }
    if (Date.now() < pullArmedUntil.current) {
      pullArmedUntil.current = 0;
      const art = await pullFromPlaying();
      const at = frame.palm ? toScreen(frame.palm) : { x: window.innerWidth / 2, y: window.innerHeight / 2 };
      if (art) ripple(at.x, at.y);
    }
  };

  const onFrame = (frame: HandFrame) => {
    const now = performance.now();
    if (frame.palm) {
      const s = toScreen(frame.palm);
      const lp = lastPalm.current;
      if (lp) {
        const dt = Math.max(16, now - lp.t) / 1000;
        velocity.current = { x: velocity.current.x * 0.6 + ((s.x - lp.x) / dt) * 0.4, y: velocity.current.y * 0.6 + ((s.y - lp.y) / dt) * 0.4 };
      }
      lastPalm.current = { ...s, t: now };
      palm.current = frame.palm;
      palmLostAt.current = 0;
    } else if (!palmLostAt.current) {
      palmLostAt.current = now;
    }
    const m = modeRef.current;
    if (m === 'lift') {
      if (frame.palm) follow();
      // The hand left the camera (carrying it away), or it's been held a while: it leaves the screen.
      const gone = palmLostAt.current && now - palmLostAt.current > 200;
      if (gone) {
        const v = velocity.current;
        const len = Math.hypot(v.x, v.y);
        const dir = len > 60 ? { x: v.x / len, y: v.y / len } : { x: 0, y: -1 };
        leftAt.current = dir;
        const W = window.innerWidth, H = window.innerHeight;
        setTarget({ x: W / 2 + dir.x * W * 0.9, y: H / 2 + dir.y * H * 0.9, s: 0.18, o: 0, blur: 8, ease: 0.3 });
        setMode('away');
        // Gone with your hand: the screen comes back behind it.
        window.setTimeout(() => {
          if (modeRef.current !== 'away') return;
          setMode('idle');
          document.getElementById('root')?.animate([{ opacity: 0, transform: 'scale(.96)' }, { opacity: 1, transform: 'scale(1)' }], { duration: 260, easing: 'ease-out' });
        }, 260);
      }
      return;
    }
    // A song is in the air from another device and your fist is here: it rides in your hand.
    if (m === 'idle' && elsewhere.current && frame.pose === 'fist' && frame.palm) {
      const it = elsewhere.current;
      setImage({ src: it.snapshot.track.thumbnail || '', full: false });
      const s = toScreen(frame.palm);
      // It materialises in your fist.
      jump({ x: s.x, y: s.y, s: 0.12, rx: 10, ry: 0, o: 0, blur: 6 });
      setTarget({ x: s.x, y: s.y, s: 0.4, rx: 10, ry: 0, o: 1, blur: 0, ease: 0.45 });
      setMode('carry');
      burst(s.x, s.y, false);
      return;
    }
    if (m === 'carry') {
      if (frame.palm) follow();
      if (!elsewhere.current) {
        setTarget({ o: 0, s: 0.25, blur: 6, ease: 0.2 });
        window.setTimeout(() => { if (modeRef.current === 'carry') setMode('idle'); }, 350);
      } else if (palmLostAt.current && now - palmLostAt.current > 500) {
        // Your hand left this screen: the song goes with it (it shows wherever your fist goes next).
        setTarget({ o: 0, s: 0.25, blur: 6, ease: 0.35 });
        window.setTimeout(() => { if (modeRef.current === 'carry') setMode('idle'); }, 200);
      }
    }
  };

  const camera = useAirCamera(enabled, (e, f) => { onGesture(e, f); }, onFrame);
  useEffect(() => { onCamera(camera); }, [camera.status, camera.light, camera.glow, camera.night]);

  if (!enabled) return null;
  // Outside the app's own tree: the app itself shrinks into your hand, this layer must not.
  return createPortal(
    <div ref={overlayRef} className="fixed inset-0 z-[190] pointer-events-none" aria-hidden>
      <style>{`
        @keyframes gtAirRipple { 0% { transform: translate(-50%,-50%) scale(.2); opacity: .9; } 100% { transform: translate(-50%,-50%) scale(5); opacity: 0; } }
      `}</style>
      {mode !== 'idle' && (
        <>
          {/* the room goes dim around what you're holding */}
          <div ref={shadeRef} className="absolute inset-0" style={{ opacity: 0, background: 'radial-gradient(ellipse at center, rgba(0,0,0,.35), rgba(0,0,0,.82))', backdropFilter: 'blur(4px)' }} />
          <div
            ref={cardRef}
            data-air="card"
            className="absolute left-1/2 top-1/2 overflow-hidden will-change-transform"
            style={{
              width: image?.full ? '100vw' : 'min(46vh, 520px)',
              height: image?.full ? '100vh' : 'min(46vh, 520px)',
              marginLeft: image?.full ? '-50vw' : 'calc(min(46vh, 520px) / -2)',
              marginTop: image?.full ? '-50vh' : 'calc(min(46vh, 520px) / -2)',
              opacity: 0,
              boxShadow: '0 40px 120px rgba(0,0,0,.8), 0 0 0 1px rgba(255,255,255,.14), 0 0 60px rgba(224,83,108,.25)',
              background: '#111',
            }}
          >
            {image?.src && <img src={image.src} alt="" className="w-full h-full object-cover" draggable={false} />}
            {/* a glassy sheen that catches the light as it tilts */}
            <div className="absolute inset-0" style={{ background: 'linear-gradient(125deg, rgba(255,255,255,.22), rgba(255,255,255,0) 38%, rgba(255,255,255,0) 70%, rgba(255,255,255,.08))' }} />
          </div>
        </>
      )}
      <div ref={rippleRef} className="absolute w-40 h-40 rounded-full" style={{ left: -999, top: -999, border: '3px solid rgba(255,255,255,.85)', boxShadow: '0 0 40px rgba(224,83,108,.8), inset 0 0 30px rgba(224,83,108,.5)', opacity: 0 }} />
      {/* the song in your fist glows and breathes */}
      {mode === 'carry' && <style>{`[data-air="card"] { animation: gtAirBreathe 900ms ease-in-out infinite; } @keyframes gtAirBreathe { 50% { box-shadow: 0 40px 120px rgba(0,0,0,.8), 0 0 0 2px rgba(255,255,255,.35), 0 0 110px rgba(224,83,108,.75); } }`}</style>}
    </div>,
    document.body,
  );
}
