package com.ghosttunes.mobile.handoff

/**
 * "Wave over phone": pass your hand over the top of the phone twice, quickly. Uses the proximity
 * sensor, which has its own infrared light, so it works in a completely dark room.
 *
 * A wave is a short "near" (the hand passing over the sensor, [MIN_NEAR_MS]..[MAX_NEAR_MS]) followed by
 * "far" again. Two waves within [WINDOW_MS] (from the first hand-over to the end of the second) fire.
 * Built not to fire by accident:
 *  - staying near (phone in a pocket or bag, held to your face on a call) is never a wave, and after
 *    that the sensor must read far for [SETTLE_MS] before a wave counts again (taking the phone out of
 *    a pocket doesn't count as a wave either);
 *  - one wave, or two slow ones, do nothing;
 *  - after firing, [COOLDOWN_MS] of quiet.
 * Pure logic (no Android), tested on the PC.
 */
class WaveDetector {
    /** Last reading; null until the first one after (re)starting. */
    private var near: Boolean? = null
    private var nearSince = 0L
    private var farSince = 0L
    /** When the hand first came over in the current pair (null = no first wave yet). */
    private var firstWaveAt: Long? = null
    private var lastFire: Long? = null
    /** Whether the sensor has read far long enough (calm) for a wave to count. */
    private var settled = false

    /** Feed each proximity change (Android also sends one reading right after registering). True = fire. */
    fun feed(isNear: Boolean, nowMs: Long): Boolean {
        val was = near
        if (was == isNear) return false
        near = isNear
        if (was == null) {
            // First reading: if it's near we don't know for how long, so it can't be a wave.
            if (isNear) { nearSince = Long.MIN_VALUE / 4; settled = false } else farSince = nowMs
            return false
        }
        if (isNear) {
            if (nowMs - farSince >= SETTLE_MS) settled = true
            nearSince = nowMs
            return false
        }
        farSince = nowMs
        val held = nowMs - nearSince
        if (held > MAX_NEAR_MS) {
            // Pocket, face, a hand resting on it: not a wave.
            settled = false
            firstWaveAt = null
            return false
        }
        if (!settled || held < MIN_NEAR_MS) return false
        lastFire?.let { if (nowMs - it < COOLDOWN_MS) return false }
        val first = firstWaveAt
        if (first != null && nowMs - first <= WINDOW_MS) {
            firstWaveAt = null
            lastFire = nowMs
            return true
        }
        // The first wave (or the previous one was too long ago: start a new pair with this one).
        firstWaveAt = nearSince
        return false
    }

    fun reset() {
        near = null
        firstWaveAt = null
        settled = false
    }

    companion object {
        // Forgiving timings: many phones' proximity sensors report late and only on change.
        const val MIN_NEAR_MS = 20L
        const val MAX_NEAR_MS = 1_000L
        const val WINDOW_MS = 2_200L
        const val SETTLE_MS = 300L
        const val COOLDOWN_MS = 5_000L
    }
}
