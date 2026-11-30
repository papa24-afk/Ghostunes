import React, { useCallback, useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Captions, CaptionsOff, Loader2, Maximize, Minimize, Pause, Play, SkipBack, SkipForward } from 'lucide-react';
import { getApiUrl } from '../utils/api';
import { MusicClock, VideoSync } from '../utils/videoSync';
import { mapSongToVideo, offsetAt, songAt, SyncMap } from '../utils/audioAlign';
import { findActiveLyricIndex } from '../utils/lyricsParser';
import { LyricLine } from '../types';

export const hasVideo = (id?: string | null) => Boolean(id && /^[A-Za-z0-9_-]{11}$/.test(id));

const fmt = (s: number) => (Number.isFinite(s) && s >= 0 ? `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}` : '0:00');

/** "Song | Video" switch for the player bar (like YouTube Music's). */
export function SongVideoSwitch({ video, onChange }: { video: boolean; onChange: (video: boolean) => void }) {
  return (
    <div className="flex items-center p-0.5 rounded-full bg-white/[0.06] border border-white/10" role="group" aria-label="Song or video">
      {([['Song', false], ['Video', true]] as const).map(([label, isVideo]) => (
        <button
          key={label}
          onClick={() => onChange(isVideo)}
          aria-pressed={video === isVideo}
          className={`px-3 py-1 rounded-full text-[11px] font-semibold transition-colors cursor-pointer ${video === isVideo ? 'bg-white text-black' : 'text-zinc-300 hover:text-white'}`}
        >
          {label}
        </button>
      ))}
    </div>
  );
}

/**
 * Video mode: the song's real music video filling the app window (F or the button: whole screen).
 *
 * When this PC is playing you hear the music video itself (picture and sound always match) and the song
 * keeps time silently underneath: it follows the video by ear (the two are matched by the notes playing,
 * so intros, skits and edits are handled), so the progress bar and lyrics show what you hear. The CC
 * button lays the lyrics over the video like subtitles. When your phone is playing, the video is silent
 * and follows the phone.
 */
export function VideoPanel(props: {
  trackId: string;
  title: string;
  artist: string;
  songDuration: number;
  getTime: () => number;
  isPlaying: boolean;
  withSound: boolean;
  volume: number;
  lyrics: LyricLine[];
  onSoundTaken: (taken: boolean) => void;
  /** Move the (silent) song to this second, to follow the video you hear. */
  setSongTime: (seconds: number) => void;
  onTogglePlay: () => void;
  onNext: () => void;
  onPrevious: () => void;
  onSeek: (seconds: number) => void;
  onClose: () => void;
}) {
  const { trackId, title, artist, songDuration, getTime, isPlaying, withSound, volume, lyrics } = props;
  const root = useRef<HTMLDivElement | null>(null);
  const video = useRef<HTMLVideoElement | null>(null);
  const sound = useRef<HTMLAudioElement | null>(null);
  const [videoId, setVideoId] = useState<string | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'none'>('loading');
  const [controls, setControls] = useState(true);
  const [subtitles, setSubtitles] = useState(true);
  const [fullScreen, setFullScreen] = useState(false);
  const [now, setNow] = useState(0);
  // Sharpness: what the screen can show (720p on most laptops, 1080p on big screens), one step lower
  // each time the picture keeps stalling on a slow network.
  const [height, setHeight] = useState(() => {
    const px = window.screen.height * (window.devicePixelRatio || 1);
    return px >= 1400 ? 1080 : px >= 900 ? 720 : 480;
  });
  const stalls = useRef<number[]>([]);
  const resumeAt = useRef<number | null>(null);
  const mapRef = useRef<SyncMap | null>(null);
  /** The ear-match is settled (found, or not possible / taking too long): the video's sound may take over. */
  const mapSettled = useRef(false);
  const sameVideo = useRef(false);
  const ref = useRef(props);
  ref.current = props;
  const hasSound = useRef(false);
  const hideTimer = useRef<number | undefined>(undefined);

  const releaseSound = useCallback(() => {
    if (sound.current) sound.current.muted = true;
    if (!hasSound.current) return;
    hasSound.current = false;
    ref.current.onSoundTaken(false);
  }, []);

  // Which video: the official music video when there is one; then map the song onto it by ear.
  useEffect(() => {
    let stop = false;
    setState('loading');
    setVideoId(null);
    mapRef.current = null;
    mapSettled.current = false;
    releaseSound();
    fetch(getApiUrl(`/api/music-video?title=${encodeURIComponent(title)}&artist=${encodeURIComponent(artist)}`))
      .then(r => (r.ok ? r.json() : null))
      .catch(() => null)
      .then(j => {
        if (stop) return;
        const vid = j?.id || trackId;
        sameVideo.current = vid === trackId;
        mapSettled.current = vid === trackId;
        setVideoId(vid);
        if (vid !== trackId) {
          // Until it's known the song keeps its own sound (the video plays silently), so the lyrics never jump.
          const giveUp = window.setTimeout(() => { mapSettled.current = true; }, 40_000);
          mapSongToVideo(trackId, vid, (id) => getApiUrl(`/api/audio-low/${id}`))
            .then(m => { if (!stop) { mapRef.current = m; mapSettled.current = true; window.clearTimeout(giveUp); } });
        }
      });
    return () => { stop = true; };
  }, [trackId, title, artist, releaseSound]);
  useEffect(() => () => releaseSound(), [releaseSound]);
  useEffect(() => { if (!withSound) releaseSound(); }, [withSound, releaseSound]);

  /** Seconds to add to a song moment to get the same moment in the video. */
  const offsetFor = (songTime: number, videoDuration: number): number => {
    if (sameVideo.current) return 0;
    if (mapRef.current) return offsetAt(mapRef.current, songTime);
    const extra = Number.isFinite(videoDuration) && songDuration > 0 ? videoDuration - songDuration : 0;
    return extra >= 0 && extra <= 30 ? extra : 0;
  };

  // Keep everything in step. Before the video's sound takes over, it's lined up with the song; after,
  // the video leads (you hear it) and the silent song follows it; the picture follows the video's sound.
  useEffect(() => {
    if (!videoId) return;
    const clock = new MusicClock();
    const pictureSync = new VideoSync();
    let ignoreUntil = 0;
    let lastSong = -1;
    let lined = false;
    let usedMap = false;
    const id = window.setInterval(() => {
      const t = performance.now();
      const p = ref.current;
      const songT = p.getTime();
      setNow(songT);
      clock.report(songT * 1000, t, p.isPlaying);
      const v = video.current;
      const a = sound.current;
      const moved = t > ignoreUntil && lastSong >= 0 && Math.abs(songT - lastSong) > 2; // you moved the song
      lastSong = songT;
      if (!p.isPlaying) return;
      let target: number | null = null;
      if (p.withSound && a && a.readyState >= 1 && !a.ended) {
        if (!hasSound.current && mapRef.current && !usedMap) { usedMap = true; lined = false; } // the match just arrived
        if (!lined || moved) {
          const want = songT + offsetFor(songT, a.duration);
          if (Math.abs(a.currentTime - want) > 0.4) a.currentTime = want;
          lined = true;
        } else if (hasSound.current && !a.paused && t > ignoreUntil) {
          // The silent song follows what you hear (lyrics, progress), by the map once it's known.
          const m = mapRef.current;
          const should = m ? songAt(m, a.currentTime) : a.currentTime - offsetFor(songT, a.duration);
          if (should !== null && should >= 0 && Math.abs(should - songT) > 0.4) {
            p.setSongTime(should);
            ignoreUntil = t + 1500;
            lastSong = -1;
          }
        }
        // Hand the sound over once the match is settled and the video's sound is running in step.
        if (!hasSound.current && mapSettled.current && lined && !a.paused && a.readyState >= 3) {
          const want = songT + offsetFor(songT, a.duration);
          if (Math.abs(a.currentTime - want) <= 0.4) {
            a.muted = false;
            hasSound.current = true;
            p.onSoundTaken(true);
          } else {
            a.currentTime = want;
          }
        }
        target = a.currentTime * 1000;
      } else if (v) {
        target = clock.estimate(t, true) + offsetFor(songT, v.duration) * 1000;
      }
      if (!v || v.readyState < 1 || v.ended || target === null) return;
      const act = pictureSync.step(v.currentTime * 1000, target, v.readyState < 3, t);
      if (act.type === 'seek') v.currentTime = act.toMs / 1000;
      else if (act.type === 'speed') v.playbackRate = act.speed;
    }, 250);
    return () => window.clearInterval(id);
  }, [videoId]);

  useEffect(() => {
    for (const el of [video.current, withSound ? sound.current : null]) {
      if (!el || state !== 'ready') continue;
      if (isPlaying) el.play().catch(() => {});
      else el.pause();
    }
  }, [isPlaying, state, withSound, videoId]);

  useEffect(() => { if (sound.current) sound.current.volume = Math.min(1, Math.max(0, volume)); }, [volume, videoId]);

  // Controls show on mouse move and fade after a moment (they stay while paused).
  const poke = useCallback(() => {
    setControls(true);
    window.clearTimeout(hideTimer.current);
    hideTimer.current = window.setTimeout(() => { if (ref.current.isPlaying) setControls(false); }, 2500);
  }, []);
  useEffect(() => { poke(); return () => window.clearTimeout(hideTimer.current); }, [poke]);

  const toggleFullScreen = useCallback(() => {
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    else root.current?.requestFullscreen().catch(() => {});
  }, []);
  useEffect(() => {
    const onChange = () => setFullScreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onChange);
    return () => document.removeEventListener('fullscreenchange', onChange);
  }, []);

  // Keys: Space play/pause, F full screen, C lyrics, Esc back to song.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.target as HTMLElement)?.tagName === 'INPUT') return;
      if (e.key === ' ') { e.preventDefault(); ref.current.onTogglePlay(); poke(); }
      else if (e.key === 'f' || e.key === 'F') { toggleFullScreen(); poke(); }
      else if (e.key === 'c' || e.key === 'C') { setSubtitles(s => !s); poke(); }
      else if (e.key === 'Escape' && !document.fullscreenElement) ref.current.onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [poke, toggleFullScreen]);

  const startAt = (duration: number) => { const s = getTime(); return s + offsetFor(s, duration); };
  const line = lyrics.length ? findActiveLyricIndex(lyrics, now + 0.15) : -1;
  const current = line >= 0 ? lyrics[line]?.text : '';
  const next = lyrics[line + 1]?.text || '';

  // Drawn at the top of the page (above every panel, like the queue), not inside the player.
  return createPortal((
    <div
      ref={root}
      onMouseMove={poke}
      onClick={poke}
      className={`fixed inset-0 z-[1000] bg-black select-none ${controls ? '' : 'cursor-none'}`}
      role="dialog"
      aria-label={`Video: ${title}`}
    >
      {videoId && (
        <video
          key={`${videoId}-${height}`}
          ref={video}
          src={getApiUrl(`/api/video/${videoId}?h=${height}`)}
          muted
          playsInline
          preload="auto"
          className="absolute inset-0 w-full h-full object-contain bg-black"
          onLoadedMetadata={(e) => {
            const t = resumeAt.current ?? startAt(e.currentTarget.duration);
            resumeAt.current = null;
            if (Number.isFinite(t)) e.currentTarget.currentTime = t;
          }}
          onCanPlay={() => setState(s => (s === 'loading' ? 'ready' : s))}
          onWaiting={(e) => {
            // Stalled 3 times in 30 s: the network can't keep up, step down a size (from the same moment).
            const t = performance.now();
            stalls.current = [...stalls.current.filter(x => t - x < 30_000), t];
            if (stalls.current.length >= 3 && height > 360 && state === 'ready') {
              stalls.current = [];
              resumeAt.current = e.currentTarget.currentTime;
              setHeight(h => (h > 720 ? 720 : h > 480 ? 480 : 360));
            }
          }}
          onError={() => { setState('none'); releaseSound(); }}
        />
      )}
      {videoId && withSound && (
        <audio
          key={`sound-${videoId}`}
          ref={sound}
          src={getApiUrl(`/api/stream/${videoId}`)}
          muted
          preload="auto"
          onLoadedMetadata={(e) => { const t = startAt(e.currentTarget.duration); if (Number.isFinite(t)) e.currentTarget.currentTime = t; }}
          onWaiting={() => { if (hasSound.current) ref.current.onSoundTaken(false); }}
          onPlaying={() => { if (hasSound.current) ref.current.onSoundTaken(true); /* the first hand-over happens in step, above */ }}
          onEnded={releaseSound}
          onError={releaseSound}
        />
      )}

      {state !== 'ready' && (
        <div className="absolute inset-0 flex items-center justify-center text-sm text-zinc-400">
          {state === 'loading' ? <Loader2 className="w-8 h-8 animate-spin text-zinc-300" /> : 'No video for this song'}
        </div>
      )}

      {/* Lyrics as subtitles */}
      {subtitles && current && (
        <div className={`absolute left-1/2 -translate-x-1/2 w-[min(900px,90vw)] text-center pointer-events-none transition-all ${controls ? 'bottom-32' : 'bottom-12'}`}>
          <p className="text-2xl md:text-3xl font-bold text-white [text-shadow:0_2px_12px_rgba(0,0,0,0.9)]">{current}</p>
          {next && <p className="mt-1 text-base text-white/55 [text-shadow:0_2px_10px_rgba(0,0,0,0.9)]">{next}</p>}
        </div>
      )}

      {/* Controls */}
      <div className={`absolute inset-0 transition-opacity duration-300 ${controls ? 'opacity-100' : 'opacity-0 pointer-events-none'}`}>
        {/* Keeps clear of the window's minimise / maximise / close buttons (desktop, not in full screen). */}
        <div className="absolute top-0 inset-x-0 flex items-center gap-4 px-6 py-4 bg-gradient-to-b from-black/75 to-transparent" style={fullScreen ? undefined : { paddingRight: 'calc(24px + var(--wco-right))' }}>
          <SongVideoSwitch video onChange={(v) => { if (!v) props.onClose(); }} />
          <div className="min-w-0 flex-1">
            <p className="text-sm font-semibold text-white truncate">{title}</p>
            <p className="text-xs text-zinc-300 truncate">{artist}</p>
          </div>
          {lyrics.length > 0 && (
            <button onClick={(e) => { e.stopPropagation(); setSubtitles(s => !s); }} className={`p-2 rounded-full hover:bg-white/10 cursor-pointer ${subtitles ? 'text-[#e0536c]' : 'text-white'}`} title={subtitles ? 'Hide lyrics (C)' : 'Show lyrics (C)'} aria-pressed={subtitles}>
              {subtitles ? <Captions className="w-5 h-5" /> : <CaptionsOff className="w-5 h-5" />}
            </button>
          )}
          <button onClick={(e) => { e.stopPropagation(); toggleFullScreen(); }} className="p-2 rounded-full text-white hover:bg-white/10 cursor-pointer" title={fullScreen ? 'Exit full screen (F)' : 'Full screen (F)'}>
            {fullScreen ? <Minimize className="w-5 h-5" /> : <Maximize className="w-5 h-5" />}
          </button>
        </div>

        <div className="absolute bottom-0 inset-x-0 px-6 pb-5 pt-10 bg-gradient-to-t from-black/80 to-transparent">
          <div className="flex items-center gap-3 text-[11px] text-zinc-300 tabular-nums">
            <span>{fmt(now)}</span>
            <input
              type="range" min={0} max={Math.max(1, songDuration)} step={0.5} value={Math.min(now, songDuration || now)}
              onChange={(e) => props.onSeek(Number(e.target.value))}
              onClick={(e) => e.stopPropagation()}
              className="flex-1 accent-[#e0536c] cursor-pointer"
              aria-label="Seek"
            />
            <span>{fmt(songDuration)}</span>
          </div>
          <div className="mt-2 flex items-center justify-center gap-6">
            <button onClick={(e) => { e.stopPropagation(); props.onPrevious(); }} className="p-2 rounded-full text-white hover:bg-white/10 cursor-pointer" aria-label="Previous"><SkipBack className="w-6 h-6 fill-current" /></button>
            <button onClick={(e) => { e.stopPropagation(); props.onTogglePlay(); }} className="w-14 h-14 rounded-full bg-white text-black flex items-center justify-center hover:scale-105 transition-transform cursor-pointer" aria-label={isPlaying ? 'Pause' : 'Play'}>
              {isPlaying ? <Pause className="w-6 h-6 fill-current" /> : <Play className="w-6 h-6 fill-current ml-0.5" />}
            </button>
            <button onClick={(e) => { e.stopPropagation(); props.onNext(); }} className="p-2 rounded-full text-white hover:bg-white/10 cursor-pointer" aria-label="Next"><SkipForward className="w-6 h-6 fill-current" /></button>
          </div>
        </div>
      </div>
    </div>
  ), document.body);
}
