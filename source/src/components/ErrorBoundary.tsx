import React from 'react';

/**
 * If a part of the screen hits a bug, show a calm "Something went wrong" with Reload instead of the
 * whole app going blank. The error is written to the console (the desktop log keeps it).
 */
export class ErrorBoundary extends React.Component<{ children: React.ReactNode }, { error: Error | null }> {
  state = { error: null as Error | null };

  static getDerivedStateFromError(error: Error) {
    return { error };
  }

  componentDidCatch(error: Error, info: React.ErrorInfo) {
    console.error('[Ghosttunes] Screen error:', error?.message, info?.componentStack?.split('\n').slice(0, 6).join(' | '));
  }

  render() {
    if (!this.state.error) return this.props.children;
    return (
      <div className="h-screen w-screen flex items-center justify-center bg-[#09090b] text-white">
        <div className="max-w-sm text-center px-6">
          <h1 className="text-lg font-semibold">Something went wrong</h1>
          <p className="mt-2 text-sm text-zinc-400">Ghosttunes hit a problem on this screen. Your music and library are safe.</p>
          <div className="mt-5 flex justify-center gap-2">
            <button onClick={() => this.setState({ error: null })} className="px-4 py-2 rounded-full border border-white/15 text-sm hover:bg-white/10 cursor-pointer">Try again</button>
            <button onClick={() => window.location.reload()} className="px-4 py-2 rounded-full bg-[#e0536c] text-black text-sm font-semibold hover:bg-[#e8687f] cursor-pointer">Reload</button>
          </div>
        </div>
      </div>
    );
  }
}
