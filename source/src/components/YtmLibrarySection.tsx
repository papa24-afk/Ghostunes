import React, { useEffect, useState } from 'react';
import { Heart, ListMusic, Loader2 } from 'lucide-react';
import { getApiUrl } from '../utils/api';
import { isDesktopApp } from '../services/desktopService';
import { Artwork } from './Artwork';

export interface YtmPlaylist { id: string; title: string; subtitle?: string; thumbnail?: string }

/** Title/cover of account playlists you opened ("ytm:<id>" / "sp:<id>"), for the playlist page. */
export const accountPlaylistInfo = new Map<string, YtmPlaylist>();

export type Service = 'ytm' | 'spotify';
export const SERVICES: Record<Service, { label: string; api: string; likedId: string; blurb: string; signIn: () => Promise<{ ok: boolean; reason?: string } | undefined>; signOut: () => Promise<unknown> }> = {
  ytm: {
    label: 'YouTube Music', api: '/api/ytm', likedId: 'LM', blurb: 'Sign in to see your playlists and liked songs here.',
    signIn: async () => window.electronAPI?.ytmSignIn?.(), signOut: async () => window.electronAPI?.ytmSignOut?.(),
  },
  spotify: {
    label: 'Spotify', api: '/api/spotify-account', likedId: 'liked', blurb: 'Sign in to see your playlists and Liked Songs here. Songs play through Ghosttunes.',
    signIn: async () => window.electronAPI?.spotifySignIn?.(), signOut: async () => window.electronAPI?.spotifySignOut?.(),
  },
};
const EXPIRED = (label: string) => `Your ${label} sign-in expired. Please sign in again.`;

/**
 * Library → "YouTube Music": sign in with your Google account (official Google page, in its own
 * window) to see your YouTube Music playlists and liked songs here.
 */
export function YtmLibrarySection({ onOpenPlaylist, service = 'ytm', onChanged }: { onOpenPlaylist: (p: YtmPlaylist) => void; service?: Service; onChanged?: () => void }) {
  const svc = SERVICES[service];
  const [account, setAccount] = useState<{ signedIn: boolean; name?: string; photo?: string } | null>(null);
  const [playlists, setPlaylists] = useState<YtmPlaylist[] | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const refresh = async () => {
    setError(null);
    try {
      const acc = await (await fetch(getApiUrl(`${svc.api}/account`))).json();
      if (acc.error === 'session_expired' || acc.error === 'signed_out') { setAccount({ signedIn: false }); setError(EXPIRED(svc.label)); return; }
      setAccount(acc);
      if (acc.signedIn) {
        const res = await (await fetch(getApiUrl(`${svc.api}/playlists`))).json();
        if (res.error) setError(res.error === 'session_expired' || res.error === 'signed_out' ? EXPIRED(svc.label) : res.error === 'spotify_busy' ? `${svc.label} is busy right now. Try again in a minute.` : `Couldn't load your ${svc.label} playlists.`);
        setPlaylists(res.playlists || []);
      }
    } catch {
      setAccount({ signedIn: false });
    }
  };

  useEffect(() => { refresh(); }, []);

  const signIn = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await svc.signIn();
      if (r?.ok) { await refresh(); onChanged?.(); }
      else if (r?.reason === 'network_blocked') setError(`This network is blocking ${svc.label}'s secure sign-in (common on school or work Wi-Fi). Try another network or a phone hotspot.`);
      else if (r && r.reason !== 'closed' && r.reason !== 'already_open') setError("Sign-in didn't finish. Please try again.");
    } finally {
      setBusy(false);
    }
  };

  if (!account) return null;

  return (
    <section className="mt-6">
      <div className="flex items-center justify-between mb-3">
        <h2 className="text-sm font-semibold text-white">{svc.label}</h2>
        {/* Signing out lives in Your accounts (the profile picture at the top): one place for accounts. */}
      </div>

      {!account.signedIn ? (
        <div className="flex items-center justify-between gap-4 p-4 rounded-2xl bg-white/[0.03] border border-white/10">
          <div className="min-w-0">
            <p className="text-sm font-semibold text-white">Bring your {svc.label} library</p>
            <p className="text-xs text-zinc-400 mt-0.5">{svc.blurb}</p>
            {error && <p className="text-xs text-rose-400 mt-1">{error}</p>}
          </div>
          {isDesktopApp() ? (
            <button onClick={signIn} disabled={busy} className="flex-shrink-0 flex items-center gap-2 px-4 py-2 rounded-full bg-white text-black text-xs font-semibold hover:bg-zinc-200 disabled:opacity-60 cursor-pointer">
              {busy && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              Sign in
            </button>
          ) : (
            <span className="text-xs text-zinc-500 flex-shrink-0">Available in the desktop app</span>
          )}
        </div>
      ) : (
        <div className="space-y-1">
          <div className="flex items-center gap-3 px-2 pb-2">
            <span className="w-8 h-8 rounded-full overflow-hidden bg-zinc-800 flex-shrink-0">
              {account.photo ? <img src={account.photo} alt="" className="w-full h-full object-cover" referrerPolicy="no-referrer" /> : null}
            </span>
            <span className="text-xs text-zinc-300 truncate">Signed in as <span className="text-white font-semibold">{account.name || 'your account'}</span></span>
          </div>
          {error && <p className="px-2 text-xs text-rose-400">{error}</p>}
          {playlists === null && <p className="px-2 text-xs text-zinc-500">Loading your playlists…</p>}
          {playlists?.map(p => (
            <div
              key={p.id}
              onClick={() => onOpenPlaylist(p)}
              className="flex items-center gap-3.5 p-2 rounded-2xl hover:bg-white/[0.04] transition-colors cursor-pointer group select-none"
            >
              <div className="w-12 h-12 rounded-xl overflow-hidden flex-shrink-0 bg-zinc-900 flex items-center justify-center">
                {p.id === svc.likedId ? (
                  <span className="w-full h-full bg-gradient-to-br from-[#ff2a6d] via-[#d1105a] to-[#7b003a] flex items-center justify-center"><Heart className="w-6 h-6 fill-white text-white" /></span>
                ) : p.thumbnail ? (
                  <Artwork src={p.thumbnail} alt="" />
                ) : (
                  <ListMusic className="w-5 h-5 text-zinc-500" />
                )}
              </div>
              <div className="min-w-0">
                <h3 className="text-sm font-semibold text-white truncate group-hover:text-rose-300 transition-colors">{p.title}</h3>
                <p className="text-xs text-zinc-400 mt-0.5 truncate">{p.subtitle || 'Playlist'}</p>
              </div>
            </div>
          ))}
        </div>
      )}
    </section>
  );
}
