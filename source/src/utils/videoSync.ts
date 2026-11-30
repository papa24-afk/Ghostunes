// Keeps a muted video in step with the music without stutter. Same rules as the phone's VideoSync.kt:
// a smooth clock from stepwise position reports; small drift fixed by playing the video a touch faster
// or slower (invisible); only big gaps jump, rarely, and slightly ahead to cover decoding time. Every
// jump makes the video re-buffer, which looks like lag, so they're kept rare. Times are in ms.

export class MusicClock {
  static readonly JITTER_MS = 400;
  private anchorPos = 0;
  private anchorAt = 0;
  private started = false;

  /** Feed each reported position; small jitter is ignored, real jumps (seeks, new song) re-anchor. */
  report(posMs: number, nowMs: number, playing: boolean): void {
    const predicted = this.estimate(nowMs, playing);
    // Reports are only ever late, never early: one ahead of our estimate is the freshest truth.
    if (!this.started || !playing || Math.abs(posMs - predicted) > MusicClock.JITTER_MS || posMs > predicted) {
      this.anchorPos = posMs;
      this.anchorAt = nowMs;
      this.started = true;
    }
  }

  estimate(nowMs: number, playing: boolean): number {
    return playing ? this.anchorPos + (nowMs - this.anchorAt) : this.anchorPos;
  }
}

export type SyncAction = { type: 'speed'; speed: number } | { type: 'seek'; toMs: number } | { type: 'none' };

export class VideoSync {
  static readonly DEAD_ZONE_MS = 60; // lips and sound line up within ~1/16 s
  static readonly CATCH_UP_MS = 4000;
  static readonly MAX_NUDGE = 0.08;
  static readonly SEEK_OVER_MS = 2500;
  static readonly SEEK_COOLDOWN_MS = 4000;
  static readonly SEEK_LEAD_MS = 350;
  static readonly MAX_COOLDOWN_MS = 30000;
  static readonly RELOCK_MS = 15000;
  private lastSeekAt = -1e12;
  private speed = 1;
  private cooldown = VideoSync.SEEK_COOLDOWN_MS;
  private lockedSince = -1e12;

  private seekCost = 0; // how long the last jump took to get going again (the network's speed)
  private awaitingSeek = false;

  step(videoMs: number, targetMs: number, buffering: boolean, nowMs: number): SyncAction {
    if (buffering) return { type: 'none' };
    if (this.awaitingSeek) { this.awaitingSeek = false; this.seekCost = Math.max(this.seekCost, nowMs - this.lastSeekAt); }
    const drift = targetMs - videoMs; // + means the video is behind
    // Locked on for a while: a later jump (a skip in the song) may happen quickly again.
    if (Math.abs(drift) < VideoSync.SEEK_OVER_MS) {
      if (nowMs - this.lockedSince > VideoSync.RELOCK_MS) { this.cooldown = VideoSync.SEEK_COOLDOWN_MS; this.seekCost = this.seekCost * 0.75; }
    } else this.lockedSince = nowMs;
    // A jump is only worth it when it costs less than the gap: on a slow network small gaps are closed
    // by playing slightly faster instead.
    const seekOver = Math.max(VideoSync.SEEK_OVER_MS, this.seekCost * 2);
    if (Math.abs(drift) > seekOver && nowMs - this.lastSeekAt > this.cooldown) {
      // If the last jump didn't hold (a slow network), wait longer before the next: 4, 8, 16, 30 s.
      if (nowMs - this.lastSeekAt < this.cooldown * 3) this.cooldown = Math.min(this.cooldown * 2, VideoSync.MAX_COOLDOWN_MS);
      this.lastSeekAt = nowMs;
      this.awaitingSeek = true;
      this.speed = 1;
      return { type: 'seek', toMs: targetMs + VideoSync.SEEK_LEAD_MS + this.seekCost };
    }
    const want = Math.abs(drift) < VideoSync.DEAD_ZONE_MS
      ? 1
      : Math.min(1 + VideoSync.MAX_NUDGE, Math.max(1 - VideoSync.MAX_NUDGE, 1 + drift / VideoSync.CATCH_UP_MS));
    if (Math.abs(want - this.speed) < 0.01 && !(want === 1 && this.speed !== 1)) return { type: 'none' };
    this.speed = want;
    return { type: 'speed', speed: want };
  }
}
