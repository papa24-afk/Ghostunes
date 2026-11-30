import React, { useEffect, useState } from 'react';
import { Heart, Play, RefreshCw } from 'lucide-react';
import { Track } from '../types';
import { getApiUrl } from '../utils/api';
import { Artwork } from './Artwork';
import { accountPlaylistInfo } from './YtmLibrarySection';

interface HomeItem { kind: 'song' | 'playlist' | 'album' | 'artist'; id: string; title: string; subtitle?: string; artist?: string; thumbnail?: string; track?: Track }
interface Section { title: string; items: HomeItem[]; source: 'ytm' | 'spotify' }

/**
 * Home, when you're signed in: your YouTube Music home (Quick picks, mixes, recommendations) and your
 * Spotify home (radio, mixes, made for you) taking turns, plus your Spotify playlists.
 */
export function AccountHome({
  onPlayTrack,
  onOpenPlaylist,
  onOpenArtist,
  isDataSaver = false,
  only,
}: {
  onPlayTrack: (track: Track, queue?: Track[]) => void;
  onOpenPlaylist: (id: string) => void;
  onOpenArtist?: (artist: string) => void;
  isDataSaver?: boolean;
  /** Just one account's rows (Explore → YouTube Music / Spotify). */
  only?: 'ytm' | 'spotify';
}) {
  const [sections, setSections] = useState<Section[]>([]);
  const [refreshKey, setRefreshKey] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const [loaded, setLoaded] = useState(false);

  useEffect(() => {
    let stop = false;
    const fresh = refreshKey > 0 ? '?fresh=1' : '';
    (async () => {
      const get = async (path: string) => {
        try {
          const res = await fetch(getApiUrl(path));
          return res.ok ? await res.json() : null;
        } catch {
          return null;
        }
      };
      const [ytmHome, spHome, spLists] = await Promise.all([get('/api/ytm/home'), get(`/api/spotify-account/home${fresh}`), get('/api/spotify-account/playlists')]);
      const ytm: Section[] = (ytmHome?.sections || []).map((s: any) => ({ ...s, source: 'ytm' }));
      const sp: Section[] = (spHome?.sections || []).map((s: any) => ({
        title: s.title,
        source: 'spotify',
        items: (s.items || []).map((p: any) => ({ kind: 'playlist', id: p.id, title: p.title, subtitle: p.subtitle, thumbnail: p.thumbnail })),
      }));
      // YouTube Music and Spotify shelves take turns, then your Spotify playlists.
      const out: Section[] = [];
      for (let i = 0; i < Math.max(ytm.length, sp.length); i++) {
        if (ytm[i]) out.push(ytm[i]);
        if (sp[i]) out.push(sp[i]);
      }
      const lists = spLists?.playlists || [];
      if (lists.length) out.push({
        title: 'Your Spotify',
        source: 'spotify',
        items: lists.map((p: any) => ({ kind: 'playlist', id: p.id, title: p.title, subtitle: p.subtitle, thumbnail: p.thumbnail })),
      });
      const shown = only ? out.filter(x => x.source === only) : out;
      if (!stop) { setSections(shown); setRefreshing(false); setLoaded(true); }
    })();
    return () => { stop = true; };
  }, [refreshKey]);

  if (!sections.length) {
    if (!loaded) return null;
    return (
      <section className="flex flex-wrap items-center justify-between gap-4 p-5 rounded-2xl bg-white/[0.03] border border-white/10">
        <div className="min-w-0">
          <p className="text-base font-semibold text-white">Make Home yours</p>
          <p className="text-sm text-zinc-400 mt-0.5">Sign in to YouTube Music or Spotify to see your mixes, picks and playlists here.</p>
        </div>
        <button
          onClick={() => window.dispatchEvent(new CustomEvent('ghosttunes:open-accounts'))}
          className="px-4 py-2 rounded-full bg-white text-black text-sm font-semibold hover:bg-zinc-200 cursor-pointer"
        >
          Sign in
        </button>
      </section>
    );
  }

  const open = (s: Section, item: HomeItem) => {
    if (item.kind === 'song') {
      const songs = s.items.filter(i => i.kind === 'song').map(toTrack);
      const t = toTrack(item);
      onPlayTrack(t, songs.length > 1 ? songs : [t]);
    } else if (item.kind === 'artist') {
      onOpenArtist?.(item.title);
    } else {
      const key = `${s.source === 'ytm' ? 'ytm:' : 'sp:'}${item.id}`;
      accountPlaylistInfo.set(key, { id: item.id, title: item.title, subtitle: item.subtitle, thumbnail: item.thumbnail });
      onOpenPlaylist(key);
    }
  };

  return (
    <>
      <div className="flex items-center justify-between -mb-4">
        <span className="text-[11px] uppercase tracking-wider text-zinc-500">From YouTube Music and Spotify</span>
        <button
          onClick={() => { setRefreshing(true); setRefreshKey(k => k + 1); }}
          disabled={refreshing}
          className="flex items-center gap-1.5 text-xs text-zinc-400 hover:text-white cursor-pointer disabled:opacity-50"
          title="Get fresh picks from your accounts"
        >
          <RefreshCw className={`w-3.5 h-3.5 ${refreshing ? 'animate-spin' : ''}`} /> Refresh
        </button>
      </div>
      {sections.map((s, si) => (
        <section key={`${s.source}-${si}`}>
          <div className="flex items-baseline gap-2 mb-3">
            <h2 className="font-serif text-xl">{s.title}</h2>
            <span className="text-[11px] text-zinc-500">{s.source === 'ytm' ? 'YouTube Music' : 'Spotify'}</span>
          </div>
          <div className="flex gap-4 overflow-x-auto pb-2 scrollbar-none">
            {s.items.map(item => (
              <button key={`${item.kind}-${item.id}`} onClick={() => open(s, item)} className="group w-[160px] flex-shrink-0 text-left cursor-pointer" title={item.title}>
                <div className={`relative w-[160px] h-[160px] overflow-hidden border border-white/10 group-hover:border-white/25 transition-colors ${item.kind === 'artist' ? 'rounded-full' : 'rounded-xl'}`}>
                  {item.id === 'liked' || item.id === 'LM' ? (
                    <span className="w-full h-full bg-gradient-to-br from-[#ff2a6d] via-[#d1105a] to-[#7b003a] flex items-center justify-center"><Heart className="w-10 h-10 fill-white text-white" /></span>
                  ) : (
                    <Artwork src={item.thumbnail} trackId={item.kind === 'song' ? item.id : undefined} alt="" isDataSaver={isDataSaver} />
                  )}
                  <span className="absolute right-2 bottom-2 w-9 h-9 rounded-full bg-white text-black flex items-center justify-center shadow-lg opacity-0 group-hover:opacity-100 transition-opacity">
                    <Play className="w-4 h-4 fill-current ml-0.5" />
                  </span>
                </div>
                <p className="mt-2 text-sm font-semibold text-white truncate">{item.title}</p>
                {item.subtitle && <p className="text-xs text-zinc-400 truncate">{item.subtitle}</p>}
              </button>
            ))}
          </div>
        </section>
      ))}
    </>
  );
}

function toTrack(i: HomeItem): Track {
  if (i.track) return i.track;
  return { id: i.id, title: i.title, artist: i.artist || i.subtitle || '', album: '', duration: '', durationSeconds: 0, thumbnail: i.thumbnail || `https://i.ytimg.com/vi/${i.id}/hqdefault.jpg` } as Track;
}
