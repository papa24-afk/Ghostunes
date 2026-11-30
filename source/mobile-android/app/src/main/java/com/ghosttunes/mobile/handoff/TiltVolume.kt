package com.ghosttunes.mobile.handoff

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt

/**
 * Tilt the phone to change the PC's volume (while the phone controls the PC): tip it to the right and
 * hold it there for a step up, to the left for a step down; keep holding to keep stepping.
 *
 * Built not to fire by accident: the tilt must pass [START_DEG] and stay there for [HOLD_MS] (a quick
 * wobble or a flick doesn't count), and after a step the phone must come back near level ([RESET_DEG])
 * or keep holding for [REPEAT_MS] before the next one. Pure logic (no Android), tested on the PC.
 */
class TiltVolume {
    private var direction = 0
    private var since = 0L
    private var lastStep = 0L
    private var armed = true

    /**
     * Feed the accelerometer (x, y, z in m/s²; x points to the right edge). Returns +1 (louder), -1
     * (quieter) or 0.
     */
    fun feed(x: Float, y: Float, z: Float, nowMs: Long): Int {
        val g = sqrt(x * x + y * y + z * z)
        if (g < 7f || g > 13f) return 0 // moving, not just tilted
        return feedAngle(rollDegrees(x, g), nowMs)
    }

    /** Roll in degrees: positive when the right edge goes down. */
    fun rollDegrees(x: Float, g: Float): Float = Math.toDegrees(asin((-x / g).coerceIn(-1f, 1f).toDouble())).toFloat()

    fun feedAngle(rollDeg: Float, nowMs: Long): Int {
        if (abs(rollDeg) < RESET_DEG) { direction = 0; armed = true; return 0 }
        val dir = when {
            rollDeg >= START_DEG -> 1
            rollDeg <= -START_DEG -> -1
            else -> 0
        }
        if (dir == 0) return 0
        if (dir != direction) { direction = dir; since = nowMs; return 0 }
        if (nowMs - since < HOLD_MS) return 0
        if (armed) { armed = false; lastStep = nowMs; return dir }
        if (nowMs - lastStep >= REPEAT_MS) { lastStep = nowMs; return dir }
        return 0
    }

    companion object {
        const val START_DEG = 25f
        const val RESET_DEG = 12f
        const val HOLD_MS = 350L
        const val REPEAT_MS = 600L
        const val STEP = 0.1
    }
}
