package com.ghosttunes.mobile.ui.player

import kotlin.math.abs

/**
 * Keeps a muted video in step with the music without stutter.
 *
 * The music's position arrives in steps (every ~250 ms, sometimes late), so [MusicClock] turns it into a
 * smooth clock. [VideoSync] then corrects small drift by playing the video a touch faster or slower
 * (invisible), and only jumps for big gaps (a skip in the song, a slow start), at most once every few
 * seconds and slightly ahead so the jump's own decoding time is covered. Every jump makes the video
 * re-buffer, which is what looked like lag, so they're kept rare. Same rules on the PC (VideoPanel.tsx).
 */
class MusicClock {
    private var anchorPos = 0L
    private var anchorAt = 0L
    private var started = false

    /** Feed each reported position; small jitter is ignored, real jumps (seeks, new song) re-anchor. */
    fun report(posMs: Long, nowMs: Long, playing: Boolean) {
        val predicted = estimate(nowMs, playing)
        // Reports are only ever late, never early: one ahead of our estimate is the freshest truth.
        if (!started || !playing || abs(posMs - predicted) > JITTER_MS || posMs > predicted) {
            anchorPos = posMs; anchorAt = nowMs; started = true
        }
        if (!playing) { anchorPos = posMs; anchorAt = nowMs }
    }

    fun estimate(nowMs: Long, playing: Boolean): Long = if (playing) anchorPos + (nowMs - anchorAt) else anchorPos

    companion object { const val JITTER_MS = 400L }
}

/** [nudge] = false when the video's sound is playing: speed changes would be heard, so only jump. */
class VideoSync(private val nudge: Boolean = true) {
    sealed interface Action {
        data class Speed(val speed: Float) : Action
        data class Seek(val toMs: Long) : Action
        data object None : Action
    }

    private var lastSeekAt = Long.MIN_VALUE / 2
    private var speed = 1f
    private var cooldown = SEEK_COOLDOWN_MS
    private var lockedSince = Long.MIN_VALUE / 2

    /**
     * [videoMs] where the video is, [targetMs] where it should be, [buffering] whether it's loading.
     * Returns what to do now.
     */
    private var seekCost = 0L // how long the last jump took to get going again (the network's speed)
    private var awaitingSeek = false

    fun step(videoMs: Long, targetMs: Long, buffering: Boolean, nowMs: Long): Action {
        if (buffering) return Action.None
        if (awaitingSeek) { awaitingSeek = false; seekCost = maxOf(seekCost, nowMs - lastSeekAt) }
        val drift = targetMs - videoMs // + means the video is behind
        // Locked on for a while: a later jump (a skip in the song) may happen quickly again.
        if (abs(drift) < SEEK_OVER_MS) {
            if (nowMs - lockedSince > RELOCK_MS) { cooldown = SEEK_COOLDOWN_MS; seekCost = seekCost * 3 / 4 }
        } else lockedSince = nowMs
        // A jump is only worth it when it costs less than the gap: on a slow network small gaps are closed
        // by playing slightly faster instead.
        val seekOver = maxOf(SEEK_OVER_MS, seekCost * 2)
        if (abs(drift) > seekOver && nowMs - lastSeekAt > cooldown) {
            // If the last jump didn't hold (a slow network), wait longer before the next: 4, 8, 16, 30 s.
            if (nowMs - lastSeekAt < cooldown * 3) cooldown = (cooldown * 2).coerceAtMost(MAX_COOLDOWN_MS)
            lastSeekAt = nowMs
            awaitingSeek = true
            return setSpeed(1f).let { Action.Seek(targetMs + SEEK_LEAD_MS + seekCost) }
        }
        val want = when {
            !nudge || abs(drift) < DEAD_ZONE_MS -> 1f
            else -> (1f + drift / CATCH_UP_MS.toFloat()).coerceIn(1f - MAX_NUDGE, 1f + MAX_NUDGE)
        }
        return setSpeed(want)
    }

    private fun setSpeed(want: Float): Action {
        // Only tell the player when it changes noticeably (each change is cheap but not free).
        if (abs(want - speed) < 0.01f && !(want == 1f && speed != 1f)) return Action.None
        speed = want
        return Action.Speed(want)
    }

    companion object {
        const val DEAD_ZONE_MS = 60L // lips and sound line up within ~1/16 s
        const val CATCH_UP_MS = 4_000L // a 400 ms gap closes in about 4 s
        const val MAX_NUDGE = 0.08f // never more than 8 % faster or slower (not noticeable)
        const val SEEK_OVER_MS = 2_500L
        const val SEEK_COOLDOWN_MS = 4_000L
        const val SEEK_LEAD_MS = 350L // land a little ahead: decoding after a jump takes a moment
        const val MAX_COOLDOWN_MS = 30_000L
        const val RELOCK_MS = 15_000L
    }
}
