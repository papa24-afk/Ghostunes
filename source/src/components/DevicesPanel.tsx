import React, { useEffect, useRef, useState } from 'react';
import { Monitor, MonitorSmartphone, Sparkles, Smartphone, Pause, Play, SkipBack, SkipForward, X } from 'lucide-react';
import { getApiUrl } from '../utils/api';
import { AirCameraState, cameraTooltip } from '../services/handGestureService';
import { AirTransfer } from './AirTransfer';
import { HandoffSnapshot } from '../services/handoffService';

interface Device {
  id: string;
  type: 'pc' | 'phone';
  name: string;
  output?: string | null;
  online: boolean;
  via?: string;
  nowPlaying: (HandoffSnapshot & { isPlaying: boolean }) | null;
}

const post = (path: string, body: unknown) =>
  fetch(getApiUrl(path), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });

/**
 * Spotify Connect-style device list for the PC: every phone and other PC running Ghosttunes, what it's playing
 * (and through what, e.g. Bluetooth earbuds), controls for it, and moving music either way.
 */
export function DevicesPanel({
  getLocalSnapshot,
  onSentToPhone,
}: {
  /** What this PC is playing right now, or null. */
  getLocalSnapshot: () => HandoffSnapshot | null;
  /** Called once a phone is actually playing what we sent (fade out here). */
  onSentToPhone: (deviceName: string) => void;
}) {
  const [open, setOpen] = useState(false);
  const [devices, setDevices] = useState<Device[]>([]);
  const [pcName, setPcName] = useState('This PC');
  const [busy, setBusy] = useState<string | null>(null);
  const [airOn, setAirOn] = useState(() => localStorage.getItem('ghosttunes_air') === '1' || localStorage.getItem('ghosttunes_hand_catch') === '1');
  const toggleAir = () => setAirOn(on => { localStorage.setItem('ghosttunes_air', on ? '0' : '1'); localStorage.removeItem('ghosttunes_hand_catch'); return !on; });

  useEffect(() => {
    let stop = false;
    const load = async () => {
      try {
        const res = await fetch(getApiUrl('/api/devices'));
        const data = await res.json();
        if (stop) return;
        const list: Device[] = data.devices || [];
        setPcName(list.find(d => d.id === 'pc')?.name || 'This PC');
        // Phones, then the other Ghosttunes PCs on this Wi-Fi.
        setDevices(list.filter(d => d.id !== 'pc' && d.online).sort((a, b) => (a.type === b.type ? 0 : a.type === 'phone' ? -1 : 1)));
      } catch {}
    };
    load();
    const timer = window.setInterval(load, open ? 1500 : 5000);
    return () => { stop = true; window.clearInterval(timer); };
  }, [open]);

  const command = (id: string, action: string) => post(`/api/devices/${id}/command`, { action }).catch(() => null);

  const playOnPhone = async (d: Device) => {
    const snapshot = getLocalSnapshot();
    if (!snapshot) return;
    setBusy(d.id);
    try {
      await post(`/api/devices/${d.id}/play`, { snapshot });
      // Wait for the phone to report it's playing this song, then let the PC fade out.
      const deadline = Date.now() + 12000;
      while (Date.now() < deadline) {
        await new Promise(r => setTimeout(r, 300));
        const data = await (await fetch(getApiUrl('/api/devices'))).json();
        const phone = (data.devices || []).find((x: Device) => x.id === d.id);
        if (phone?.nowPlaying?.isPlaying && phone.nowPlaying.track.id === snapshot.track.id) {
          onSentToPhone(d.name);
          break;
        }
      }
    } finally {
      setBusy(null);
    }
  };

  /** Another PC is playing: carry on with its song here, then pause it there. */
  const playHereFromPc = async (d: Device) => {
    const np = d.nowPlaying;
    if (!np) return;
    setBusy(d.id);
    try {
      const res = await post('/api/handoff/push', { snapshot: { ...np, position: np.position + 0.5 } });
      if (res.ok) await command(d.id, 'pause');
    } finally {
      setBusy(null);
    }
  };

  /**
   * Air transfer with nothing in the air and nothing playing here: bring here whatever plays elsewhere
   * (a phone first, else another PC). Returns its artwork, or null when nothing plays anywhere.
   */
  const pullFromPlaying = async (): Promise<string | null> => {
    const data = await (await fetch(getApiUrl('/api/devices'))).json();
    const list: Device[] = (data.devices || []).filter((d: Device) => d.id !== 'pc' && d.online && d.nowPlaying?.isPlaying);
    const phone = list.find(d => d.type === 'phone');
    if (phone) {
      const res = await command(phone.id, 'sendToPc');
      return res && res.ok ? phone.nowPlaying?.track.thumbnail || '' : null;
    }
    const pc = list.find(d => d.type === 'pc');
    if (pc) { await playHereFromPc(pc); return pc.nowPlaying?.track.thumbnail || ''; }
    return null;
  };
  const [camera, setCamera] = useState<AirCameraState>({ status: 'off', light: 'ok', glow: 0, night: false });

  const playing = devices.some(d => d.nowPlaying?.isPlaying);

  return (
    <div className="fixed bottom-24 right-6 z-[60] flex flex-col items-end gap-2">
      {open && (
        <div className="w-[340px] rounded-2xl bg-[#121214]/95 border border-white/10 shadow-[0_20px_60px_rgba(0,0,0,0.6)] backdrop-blur-md p-3 text-white">
          <div className="flex items-center justify-between px-1 pb-2">
            <div className="text-sm font-semibold">Connect to a device</div>
            <button onClick={() => setOpen(false)} className="p-1.5 rounded-full hover:bg-white/10" aria-label="Close"><X className="w-4 h-4" /></button>
          </div>
          <div className="flex items-center gap-3 px-2 py-2 rounded-xl bg-white/[0.04]">
            <MonitorSmartphone className="w-5 h-5 text-[#e0536c]" />
            <div className="min-w-0">
              <div className="text-sm font-semibold text-[#e0536c] truncate">{pcName}</div>
              <div className="text-xs text-white/50">This PC</div>
            </div>
          </div>
          <button
            onClick={toggleAir}
            className="mt-2 w-full flex items-center justify-between gap-3 px-2 py-2 rounded-xl hover:bg-white/[0.04] text-left"
            role="switch"
            aria-checked={airOn}
          >
            <span className="min-w-0">
              <span className="flex items-center gap-2 text-sm font-semibold"><Sparkles className="w-4 h-4" /> Air transfer</span>
              <span className="block text-xs text-white/50">Grab what's playing out of the air and drop it on another screen. The camera never leaves this PC.</span>
            </span>
            <span className={`w-9 h-5 rounded-full flex-shrink-0 relative transition-colors ${airOn ? 'bg-[#e0536c]' : 'bg-white/20'}`}>
              <span className={`absolute top-0.5 w-4 h-4 rounded-full bg-white transition-all ${airOn ? 'left-[18px]' : 'left-0.5'}`} />
            </span>
          </button>
          {devices.length === 0 && (
            <div className="px-2 py-3 text-xs text-white/50">Open Ghosttunes on your phone or another PC (same Wi-Fi; phones can also pair over Bluetooth).</div>
          )}
          {devices.map(d => {
            const np = d.nowPlaying;
            const sub = [np ? `${np.isPlaying ? 'Playing' : 'Paused'} · ${np.track.title}` : 'Ready', d.output, d.via === 'bluetooth' ? 'Bluetooth' : null]
              .filter(Boolean).join(' · ');
            return (
              <div key={d.id} className="mt-2 px-2 py-2 rounded-xl hover:bg-white/[0.04]">
                <div className="flex items-center gap-3">
                  {d.type === 'pc' ? <Monitor className="w-5 h-5 text-white/80 flex-shrink-0" /> : <Smartphone className="w-5 h-5 text-white/80 flex-shrink-0" />}
                  <div className="min-w-0 flex-1">
                    <div className="text-sm font-semibold truncate">{d.name}</div>
                    <div className="text-xs text-white/50 truncate">{sub}</div>
                  </div>
                </div>
                <div className="mt-2 flex items-center gap-1.5 pl-8">
                  {np && (
                    <>
                      <button onClick={() => command(d.id, 'previous')} className="p-1.5 rounded-full hover:bg-white/10" aria-label="Previous"><SkipBack className="w-4 h-4" /></button>
                      <button onClick={() => command(d.id, 'toggle')} className="p-1.5 rounded-full bg-white text-black" aria-label={np.isPlaying ? 'Pause' : 'Play'}>
                        {np.isPlaying ? <Pause className="w-4 h-4" /> : <Play className="w-4 h-4" />}
                      </button>
                      <button onClick={() => command(d.id, 'next')} className="p-1.5 rounded-full hover:bg-white/10" aria-label="Next"><SkipForward className="w-4 h-4" /></button>
                      {np.isPlaying && (
                        <button disabled={busy === d.id} onClick={() => (d.type === 'pc' ? playHereFromPc(d) : command(d.id, 'sendToPc'))} className="ml-auto text-xs font-semibold px-3 py-1.5 rounded-full bg-white/10 hover:bg-white/15">Play here</button>
                      )}
                    </>
                  )}
                  {!np?.isPlaying && getLocalSnapshot()?.isPlaying && (
                    <button disabled={busy === d.id} onClick={() => playOnPhone(d)} className="ml-auto text-xs font-semibold px-3 py-1.5 rounded-full bg-[#e0536c] text-black disabled:opacity-50">
                      {busy === d.id ? 'Sending…' : `Play on ${d.name}`}
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}
      <AirTransfer
        enabled={airOn}
        pcName={pcName}
        getLocalSnapshot={getLocalSnapshot}
        pullFromPlaying={pullFromPlaying}
        onCamera={setCamera}
      />
      {/* Dark room: the screen edges glow to light your hand for the camera (brighter the darker it is). */}
      {camera.status !== 'off' && camera.glow > 0 && (
        <div
          className="fixed inset-0 pointer-events-none z-[59] transition-[box-shadow] duration-700"
          style={{ boxShadow: `inset 0 0 ${120 + 180 * camera.glow}px ${40 + 110 * camera.glow}px rgba(255,255,255,${(0.3 + 0.6 * camera.glow).toFixed(2)})` }}
          aria-hidden
        />
      )}
      <button
        onClick={() => setOpen(o => !o)}
        className={`flex items-center gap-2 px-3.5 py-2 rounded-full border shadow-lg backdrop-blur-md text-xs font-semibold ${playing ? 'bg-[#e0536c] text-black border-transparent' : 'bg-[#18181b]/90 text-white border-white/10'}`}
        aria-label="Devices"
      >
        <MonitorSmartphone className="w-4 h-4" />
        {playing ? devices.find(d => d.nowPlaying?.isPlaying)?.name : 'Devices'}
        {/* the camera's little light: on while air transfer is watching */}
        {camera.status !== 'off' && (
          <span
            title={cameraTooltip(camera)}
            className={`w-2 h-2 rounded-full ${camera.status === 'too-dark' || camera.status === 'no-camera' || camera.status === 'error' ? 'bg-amber-400' : camera.night ? 'bg-violet-400 animate-pulse' : 'bg-emerald-400 animate-pulse'}`}
          />
        )}
      </button>
    </div>
  );
}
