// Air transfer, the webcam part: grab (open hand -> fist) and drop (fist -> open hand), plus where the
// palm is so the song can follow your hand. See handGesture.ts for the pure logic.
//
// Night vision: in a dark room frames are stacked to cancel the noise and the contrast is stretched so a
// faint hand stands out (all inside the app: the camera's own settings are never changed), and the
// screen edges glow to light your hand (brighter the darker it is).
//
// Privacy: frames are read from the camera into memory, looked at by the hand model on this PC, and
// thrown away. Nothing is recorded or sent anywhere; the model and its runtime ship with the app.
// The camera runs only while the switch is on and the window is on screen, at 320x240, ~30 fps.
import { useEffect, useRef, useState } from 'react';
import { getApiUrl } from '../utils/api';
import {
  AirEvent, AirGestureDetector, CameraWaveDetector, HandPose, lumaGrid, LIGHT, LightLevel, applyTable, averageLuma, classifyHand, glowStrength,
  frameSpan, lightLevel, nightTable, palmCenter, stackFrame,
} from './handGesture';

export type CameraStatus = 'off' | 'starting' | 'on' | 'too-dark' | 'no-camera' | 'error';

export interface HandFrame {
  /** Steady pose right now (null = no hand, or still changing). */
  pose: HandPose | null;
  /** Palm on screen, 0..1, mirrored (move your hand right -> goes right). */
  palm: { x: number; y: number } | null;
  /** How big the hand looks (wrist to middle knuckle, share of the picture): closer = bigger. */
  size?: number;
}

export interface AirCameraState {
  status: CameraStatus;
  light: LightLevel;
  /** Screen glow to light your hand: 0 = off .. 1 = brightest. */
  glow: number;
  /** Night vision is working on the picture. */
  night: boolean;
}

const WIDTH = 320;
const HEIGHT = 240;
const FRAME_MS = 33; // ~30 fps: reacts within a few frames
const TOO_DARK_AFTER_MS = 3000;

/**
 * Whether the window is on screen: the page's own visibility, plus minimise / hide from the desktop
 * app (the page stays "visible" there when minimised, because music keeps playing).
 */
function useVisible() {
  const [pageVisible, setPageVisible] = useState(() => typeof document === 'undefined' || document.visibilityState === 'visible');
  const [windowShown, setWindowShown] = useState(true);
  useEffect(() => {
    const on = () => setPageVisible(document.visibilityState === 'visible');
    document.addEventListener('visibilitychange', on);
    const off = window.electronAPI?.onWindowShown?.(setWindowShown);
    return () => { document.removeEventListener('visibilitychange', on); off?.(); };
  }, []);
  return pageVisible && windowShown;
}

/**
 * Never change the camera's own settings (webcams remember them, for every app). Version 2.6/2.7 did
 * in the dark and could leave a webcam stuck washed-out (very bright, very low contrast): the hand
 * model then can't find a hand. If the camera looks like that, put it back to normal once.
 */
async function repairCamera(track: MediaStreamTrack) {
  try {
    const caps: any = (track as any).getCapabilities?.() || {};
    const st: any = (track as any).getSettings?.() || {};
    const frac = (v: number, c: any) => (c && typeof c.max === 'number' && c.max > c.min ? (v - c.min) / (c.max - c.min) : 0.5);
    const stuck =
      typeof st.brightness === 'number' && frac(st.brightness, caps.brightness) > 0.8 &&
      typeof st.contrast === 'number' && frac(st.contrast, caps.contrast) < 0.22;
    if (!stuck) return false;
    const at = (c: any, f: number) => Math.round(c.min + (c.max - c.min) * f);
    const adv: any = { brightness: at(caps.brightness, 0.68), contrast: at(caps.contrast, 0.5) };
    if (caps.exposureMode?.includes?.('continuous')) adv.exposureMode = 'continuous';
    if (caps.exposureCompensation) adv.exposureCompensation = at(caps.exposureCompensation, 0.5);
    await track.applyConstraints({ advanced: [adv] });
    console.warn('[Air] camera settings were stuck from an older version; put back to normal');
    return true;
  } catch {
    return false;
  }
}

/**
 * Runs the camera + hand model while [enabled] and the window is on screen. Calls [onGesture] on a grab
 * or a drop, and [onFrame] every frame with the hand's pose and position (for the animation).
 */
export function useAirCamera(
  enabled: boolean,
  onGesture: (event: Exclude<AirEvent, 'none'> | 'wave', frame: HandFrame) => void,
  onFrame: (frame: HandFrame) => void,
): AirCameraState {
  const visible = useVisible();
  const [state, setState] = useState<AirCameraState>({ status: 'off', light: 'ok', glow: 0, night: false });
  const cb = useRef({ onGesture, onFrame });
  cb.current = { onGesture, onFrame };

  useEffect(() => {
    if (!enabled || !visible) {
      setState({ status: 'off', light: 'ok', glow: 0, night: false });
      return;
    }
    let stopped = false;
    let stream: MediaStream | null = null;
    let timer: number | undefined;
    let landmarker: { detectForVideo: (img: HTMLCanvasElement, t: number) => { landmarks: { x: number; y: number; z: number }[][] }; close: () => void } | null = null;
    const detector = new AirGestureDetector();
    // Two quick passes close in front of the camera: needs no hand recognition (dark rooms, poor cameras).
    const waveDetector = new CameraWaveDetector();
    let lastHandAt = -Infinity;
    let ema = 128;
    let darkSince: number | null = null;
    let smooth: { x: number; y: number } | null = null;
    let stack: Float32Array | null = null;
    let lastKey = '';

    const publish = (s: AirCameraState) => {
      const key = `${s.status}|${s.light}|${s.glow.toFixed(1)}|${s.night}`;
      if (stopped || key === lastKey) return;
      lastKey = key;
      setState(s);
    };

    const start = async () => {
      publish({ status: 'starting', light: 'ok', glow: 0, night: false });
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          video: { width: { ideal: 640 }, height: { ideal: 480 }, frameRate: { ideal: 30, max: 30 } },
          audio: false,
        });
      } catch {
        // Camera busy (another app) or blocked: keep trying quietly.
        publish({ status: 'no-camera', light: 'ok', glow: 0, night: false });
        if (!stopped) timer = window.setTimeout(start, 5000);
        return;
      }
      if (stopped) { stream.getTracks().forEach(t => t.stop()); return; }
      const track = stream.getVideoTracks()[0];
      if (track) await repairCamera(track);

      try {
        const vision = await import('@mediapipe/tasks-vision');
        const fileset = {
          wasmLoaderPath: getApiUrl('/mediapipe/vision_wasm_internal.js'),
          wasmBinaryPath: getApiUrl('/mediapipe/vision_wasm_internal.wasm'),
        };
        const options = (delegate: 'GPU' | 'CPU') => ({
          baseOptions: { modelAssetPath: getApiUrl('/models/hand_landmarker.task'), delegate },
          runningMode: 'VIDEO' as const,
          numHands: 1,
          // A little more forgiving: night-vision frames are grainier.
          minHandDetectionConfidence: 0.4,
          minHandPresenceConfidence: 0.4,
          minTrackingConfidence: 0.4,
        });
        landmarker = await vision.HandLandmarker.createFromOptions(fileset, options('GPU'))
          .catch(() => vision.HandLandmarker.createFromOptions(fileset, options('CPU'))) as any;
      } catch (err) {
        // Usually the app's own server isn't up yet (just started / restarting): try again shortly.
        console.warn('[Air] hand model failed to load, retrying:', err);
        publish({ status: 'error', light: 'ok', glow: 0, night: false });
        stream?.getTracks().forEach(t => t.stop());
        stream = null;
        if (!stopped) timer = window.setTimeout(start, 3000);
        return;
      }
      if (stopped) { try { landmarker?.close(); } catch {} return; }

      const video = document.createElement('video');
      video.muted = true;
      video.playsInline = true;
      video.srcObject = stream;
      await video.play().catch(() => {});
      const canvas = document.createElement('canvas');
      canvas.width = WIDTH;
      canvas.height = HEIGHT;
      const ctx = canvas.getContext('2d', { willReadFrequently: true });
      if (!ctx) { publish({ status: 'error', light: 'ok', glow: 0, night: false }); return; }

      const tick = () => {
        if (stopped) return;
        timer = window.setTimeout(tick, FRAME_MS);
        if (video.readyState < 2 || !landmarker) return;
        const now = performance.now();
        ctx.drawImage(video, 0, 0, WIDTH, HEIGHT);
        const img = ctx.getImageData(0, 0, WIDTH, HEIGHT);
        const waved = waveDetector.feed(lumaGrid(img.data, WIDTH, HEIGHT), now);
        { const w = (window as any).__ghosttunesAirWave || ((window as any).__ghosttunesAirWave = { fired: 0, maxShare: 0 }); w.frames = (w.frames || 0) + 1; w.share = waveDetector.lastShare; w.maxShare = Math.max(w.maxShare, waveDetector.lastShare); if (waved) w.fired++; }
        const luma = averageLuma(img.data);
        ema = ema * 0.8 + luma * 0.2;
        const level = lightLevel(ema);
        const dark = ema < LIGHT.DIM;
        let detail = 255;

        // Night vision: camera exposure up, frames stacked, contrast stretched.
        if (dark) {
          if (!stack || stack.length !== img.data.length) stack = Float32Array.from(img.data);
          else stackFrame(stack, img.data, ema < 30 ? 0.45 : 0.3); // light stacking: no trail behind a moving hand
          for (let i = 0; i < img.data.length; i++) img.data[i] = stack[i];
          detail = frameSpan(img.data);
          const lut = nightTable(img.data);
          if (lut) applyTable(img.data, lut);
          ctx.putImageData(img, 0, 0);
        } else {
          stack = null;
        }
        // Too dark = even after stacking there's almost no detail left to stretch (just black).
        if (dark && detail < 8) darkSince ??= now; else darkSince = null;
        const tooDark = darkSince !== null && now - darkSince > TOO_DARK_AFTER_MS;
        (window as any).__ghosttunesAirLight = { raw: Math.round(luma), detail, enhanced: Math.round(dark ? averageLuma(img.data) : luma), night: dark };

        let pose: HandPose | null = null;
        let palm: { x: number; y: number } | null = null;
        let size = 0;
        try {
          const lm = landmarker.detectForVideo(canvas, now).landmarks?.[0];
          if (lm) {
            pose = classifyHand(lm, WIDTH / HEIGHT);
            const c = palmCenter(lm);
            if (c) palm = { x: 1 - c.x, y: c.y }; // mirror: your right is the screen's right
            size = Math.hypot((lm[0].x - lm[9].x) * (WIDTH / HEIGHT), lm[0].y - lm[9].y);
          }
        } catch {
          pose = null;
        }
        // Test hook (DevTools / automated checks): window.__ghosttunesHandSim = { pose, palm? }
        const sim = (window as any).__ghosttunesHandSim;
        if (sim && 'pose' in sim) {
          pose = sim.pose;
          palm = sim.pose ? (sim.palm ?? { x: 0.5, y: 0.5 }) : null;
        }
        // Smooth the palm so the card glides instead of jittering.
        if (palm) smooth = smooth ? { x: smooth.x + (palm.x - smooth.x) * 0.45, y: smooth.y + (palm.y - smooth.y) * 0.45 } : palm;
        else smooth = null;

        const event = detector.feed(pose, now);
        const frame: HandFrame = { pose: detector.steadyPose, palm: smooth, size: size || (sim && sim.size) || undefined };
        cb.current.onFrame(frame);
        if (palm) lastHandAt = now;
        if (event !== 'none') cb.current.onGesture(event, frame);
        // The wave is for when the hand can't be recognised (dark room, poor camera): if the hand model sees
        // your hand, open/fist does the job and moving it around must not count as a wave.
        else if (waved && now - lastHandAt > 500) cb.current.onGesture('wave', frame);
        // Test hook: window.__ghosttunesHandSim = { wave: true } plays a camera wave once.
        else if ((window as any).__ghosttunesHandSim?.wave) { (window as any).__ghosttunesHandSim.wave = false; cb.current.onGesture('wave', frame); }
        publish({ status: tooDark ? 'too-dark' : 'on', light: level, glow: glowStrength(ema), night: dark });
      };
      tick();
    };

    start();
    return () => {
      stopped = true;
      if (timer) window.clearTimeout(timer);
      stream?.getTracks().forEach(t => t.stop());
      try { landmarker?.close(); } catch {}
    };
  }, [enabled, visible]);

  return state;
}

/** Tooltip for the little camera light (no labels on screen). */
export function cameraTooltip(s: AirCameraState): string {
  switch (s.status) {
    case 'off': return 'Air transfer is off';
    case 'starting': return 'Starting the camera…';
    case 'on': return s.night ? 'Air transfer on · night vision' : 'Air transfer on';
    case 'too-dark': return 'Too dark even for night vision — wave over your phone instead';
    case 'no-camera': return 'No camera, or the camera is blocked';
    case 'error': return 'Air transfer could not start';
  }
}
