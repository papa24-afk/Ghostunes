import React, { useEffect, useRef, useState } from 'react';
import { Loader2, UserRound, X } from 'lucide-react';
import { getApiUrl } from '../utils/api';
import { isDesktopApp } from '../services/desktopService';
import { SERVICES, Service } from './YtmLibrarySection';

interface Account { signedIn: boolean; name?: string; photo?: string }

/**
 * Profile picture at the top of the app: opens Your accounts, one card each (YouTube Music, Spotify):
 * who's signed in, and sign in or out. Your playlists from them live in Library.
 */
export function ProfileMenu(_props: { onOpenPlaylist?: (id: string) => void }) {
  const [open, setOpen] = useState(false);
  const [accounts, setAccounts] = useState<Record<Service, Account | null>>({ ytm: null, spotify: null });
  const panelRef = useRef<HTMLDivElement>(null);

  const refresh = async () => {
    const get = async (s: Service): Promise<Account> => {
      try { const a = await (await fetch(getApiUrl(`${SERVICES[s].api}/account`))).json(); return a.signedIn ? a : { signedIn: false }; } catch { return { signedIn: false }; }
    };
    const [ytm, spotify] = await Promise.all([get('ytm'), get('spotify')]);
    setAccounts({ ytm, spotify });
  };

  useEffect(() => { refresh(); }, []);
  // "Sign in" elsewhere in the app (e.g. on Home) opens this panel.
  useEffect(() => {
    const open = () => { setOpen(true); refresh(); };
    window.addEventListener('ghosttunes:open-accounts', open);
    return () => window.removeEventListener('ghosttunes:open-accounts', open);
  }, []);

  // Close when clicking outside.
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (panelRef.current && !panelRef.current.contains(e.target as Node)) setOpen(false); };
    window.addEventListener('mousedown', onDown);
    return () => window.removeEventListener('mousedown', onDown);
  }, [open]);

  const photo = accounts.ytm?.photo || accounts.spotify?.photo || null;
  const anySignedIn = Boolean(accounts.ytm?.signedIn || accounts.spotify?.signedIn);

  return (
    <div className="relative" ref={panelRef}>
      <button
        onClick={() => { setOpen(o => !o); refresh(); }}
        className="w-8 h-8 rounded-full overflow-hidden bg-white/[0.06] hover:bg-white/[0.1] border border-white/10 hover:border-white/25 flex items-center justify-center text-zinc-300 transition-colors cursor-pointer"
        title="Your accounts"
        aria-label="Your accounts"
        aria-expanded={open}
      >
        {photo ? <img src={photo} alt="" className="w-full h-full object-cover" referrerPolicy="no-referrer" /> : <UserRound className="w-4 h-4" />}
      </button>
      {open && (
        <div className="absolute right-0 mt-2 w-[360px] rounded-2xl bg-[#121215] border border-white/10 shadow-[0_24px_70px_rgba(0,0,0,0.75)] p-4 z-[80]">
          <div className="flex items-center justify-between mb-3">
            <h2 className="text-base font-semibold text-white">Your accounts</h2>
            <button onClick={() => setOpen(false)} className="p-1 rounded-full text-zinc-400 hover:text-white hover:bg-white/10 cursor-pointer" aria-label="Close"><X className="w-4 h-4" /></button>
          </div>
          <div className="space-y-2">
            {(['ytm', 'spotify'] as Service[]).map(s => (
              <AccountCard key={s} service={s} account={accounts[s]} onChanged={refresh} />
            ))}
          </div>
          {anySignedIn && <p className="mt-3 text-xs text-zinc-500">Your playlists from these accounts are in Library.</p>}
        </div>
      )}
    </div>
  );
}

/** One account: photo, name and service; Sign in, or Sign out (asks first). */
function AccountCard({ service, account, onChanged }: { service: Service; account: Account | null; onChanged: () => void }) {
  const svc = SERVICES[service];
  const [busy, setBusy] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const signedIn = Boolean(account?.signedIn);

  const signIn = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await svc.signIn();
      if (r?.ok) onChanged();
      else if (r?.reason === 'network_blocked') setError(`This network is blocking ${svc.label}'s secure sign-in (common on school or work Wi-Fi). Try another network or a phone hotspot.`);
      else if (r && r.reason !== 'closed' && r.reason !== 'already_open') setError("Sign-in didn't finish. Please try again.");
    } finally {
      setBusy(false);
    }
  };

  const signOut = async () => {
    setBusy(true);
    try {
      await svc.signOut();
      setConfirming(false);
      onChanged();
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="rounded-xl bg-white/[0.04] border border-white/10 p-3">
      <div className="flex items-center gap-3">
        <span className="w-10 h-10 rounded-full overflow-hidden bg-zinc-800 flex-shrink-0 flex items-center justify-center text-zinc-400">
          {signedIn && account?.photo ? <img src={account.photo} alt="" className="w-full h-full object-cover" referrerPolicy="no-referrer" /> : <UserRound className="w-4 h-4" />}
        </span>
        <div className="min-w-0 flex-1">
          <p className="text-[11px] text-zinc-400">{svc.label}</p>
          <p className="text-sm font-semibold text-white truncate">{account === null ? '…' : signedIn ? (account?.name || 'Signed in') : 'Not signed in'}</p>
        </div>
        {account !== null && !confirming && (signedIn ? (
          <button onClick={() => setConfirming(true)} disabled={busy} className="flex-shrink-0 px-3.5 py-1.5 rounded-full border border-white/15 text-xs font-semibold text-zinc-200 hover:bg-white/10 cursor-pointer disabled:opacity-50">
            Sign out
          </button>
        ) : isDesktopApp() ? (
          <button onClick={signIn} disabled={busy} className="flex-shrink-0 flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-white text-black text-xs font-semibold hover:bg-zinc-200 cursor-pointer disabled:opacity-60">
            {busy && <Loader2 className="w-3.5 h-3.5 animate-spin" />} Sign in
          </button>
        ) : (
          <span className="text-[11px] text-zinc-500 flex-shrink-0">Desktop app only</span>
        ))}
      </div>
      {confirming && (
        <div className="mt-3 pt-3 border-t border-white/10">
          <p className="text-xs text-zinc-300">Sign out of {svc.label}? Its playlists leave your Library. Playlists you saved to your Ghosttunes library stay.</p>
          <div className="mt-2 flex justify-end gap-2">
            <button onClick={() => setConfirming(false)} disabled={busy} className="px-3 py-1.5 rounded-full text-xs text-zinc-300 hover:bg-white/10 cursor-pointer">Cancel</button>
            <button onClick={signOut} disabled={busy} className="flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-[#e0536c] text-black text-xs font-semibold hover:bg-[#e8687f] cursor-pointer disabled:opacity-60">
              {busy && <Loader2 className="w-3.5 h-3.5 animate-spin" />} Sign out
            </button>
          </div>
        </div>
      )}
      {error && <p className="mt-2 text-xs text-rose-400">{error}</p>}
    </div>
  );
}
