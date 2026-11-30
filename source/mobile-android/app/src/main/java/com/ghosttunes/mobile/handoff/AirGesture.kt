package com.ghosttunes.mobile.handoff


/**
 * Air transfer on the phone, the pure part (same rules as the PC's src/services/handGesture.ts):
 *  - [classifyHand]: fist / open / unknown from MediaPipe's 21 hand landmarks, by distances only, so it
 *    works however the hand is turned.
 *  - [AirGestureDetector]: grab = an open hand closing into a fist; drop = a fist opening. A hand that
 *    just stays open or closed never does anything.
 * No Android here: tested on the PC.
 */
object AirGesture {
    enum class Pose { Fist, Open, Unknown }
    enum class Event { None, Grab, Release }

    data class Point(val x: Float, val y: Float, val z: Float = 0f)

    private val FINGERS = listOf(intArrayOf(5, 6, 8), intArrayOf(9, 10, 12), intArrayOf(13, 14, 16), intArrayOf(17, 18, 20))

    /** [lm]: 21 points, 0..1 in the picture; [aspect] = picture width / height. */
    fun classifyHand(lm: List<Point>?, aspect: Float = 3f / 4f): Pose {
        if (lm == null || lm.size < 21) return Pose.Unknown
        // 3D (the model's z is on the same scale as x): a hand tilted toward the camera still reads right.
        fun d(a: Int, b: Int): Float {
            val dx = (lm[a].x - lm[b].x) * aspect; val dy = lm[a].y - lm[b].y; val dz = (lm[a].z - lm[b].z) * aspect
            return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        }
        val palm = d(0, 9)
        if (palm <= 0.02f) return Pose.Unknown
        var straight = 0
        var curled = 0
        for ((mcp, pip, tip) in FINGERS.map { Triple(it[0], it[1], it[2]) }) {
            val ratio = d(0, tip) / maxOf(d(0, mcp), 1e-6f)
            val bent = d(0, tip) < d(0, pip)
            if (ratio > 1.45f && !bent) straight++
            else if (ratio < 1.25f || bent) curled++
        }
        // Forgiving: one finger may be hidden or half-bent.
        return when {
            straight >= 3 && curled == 0 -> Pose.Open
            curled >= 3 && straight == 0 -> Pose.Fist
            else -> Pose.Unknown
        }
    }

    /** Middle of the palm (0..1 in the picture). */
    fun palmCenter(lm: List<Point>?): Point? {
        if (lm == null || lm.size < 21) return null
        val ids = intArrayOf(0, 5, 9, 13, 17)
        return Point(ids.map { lm[it].x }.average().toFloat(), ids.map { lm[it].y }.average().toFloat())
    }

    const val FIST_MS = 90L
    const val OPEN_MS = 110L
    const val GRAB_GAP_MS = 1_000L
    const val RELEASE_GAP_MS = 1_500L
    const val MISSING_MS = 700L
    const val COOLDOWN_MS = 600L
}

class AirGestureDetector {
    private var pose: AirGesture.Pose? = null
    private var since = 0L
    private var stableFired = false
    private var frames = 0
    private var last: Pair<AirGesture.Pose, Long>? = null
    private var lastSeen = Long.MIN_VALUE / 4
    private var lastEvent = Long.MIN_VALUE / 4
    private var lastType = AirGesture.Event.None

    /** The pose held steady right now, or null. */
    val steadyPose: AirGesture.Pose? get() = if (stableFired) pose else null

    /** Feed one camera frame's pose (null = no hand in view). */
    fun feed(p: AirGesture.Pose?, now: Long): AirGesture.Event {
        if (p == null) {
            if (now - lastSeen > AirGesture.MISSING_MS) { last = null; pose = null; stableFired = false }
            return AirGesture.Event.None
        }
        lastSeen = now
        if (p != pose) {
            val cur = pose
            if (stableFired && (cur == AirGesture.Pose.Fist || cur == AirGesture.Pose.Open)) last = cur to now
            pose = p
            since = now
            stableFired = false
            frames = 0
        }
        frames++
        if (p == AirGesture.Pose.Unknown || stableFired) return AirGesture.Event.None
        // Steady = 2 frames in a row, or held long enough (slow cameras).
        val need = if (p == AirGesture.Pose.Fist) AirGesture.FIST_MS else AirGesture.OPEN_MS
        if (frames < 2 && now - since < need) return AirGesture.Event.None
        stableFired = true
        val prev = last ?: return AirGesture.Event.None
        val gap = since - prev.second
        val ev = when {
            p == AirGesture.Pose.Fist && prev.first == AirGesture.Pose.Open && gap <= AirGesture.GRAB_GAP_MS -> AirGesture.Event.Grab
            p == AirGesture.Pose.Open && prev.first == AirGesture.Pose.Fist && gap <= AirGesture.RELEASE_GAP_MS -> AirGesture.Event.Release
            else -> AirGesture.Event.None
        }
        // The quiet time only stops the same gesture repeating.
        if (ev == AirGesture.Event.None || (ev == lastType && now - lastEvent < AirGesture.COOLDOWN_MS)) return AirGesture.Event.None
        lastEvent = now
        lastType = ev
        return ev
    }

    fun reset() { pose = null; last = null; stableFired = false }
}

/**
 * "Wave twice close in front of the camera", without recognising a hand (same rules as the PC's
 * CameraWaveDetector): the picture as a 16x12 grid of brightness changes over most of the frame when a
 * hand passes 10-20 cm in front, then goes back. Two quick passes fire. Works in the dark (the screen
 * lights the hand) and with poor cameras.
 */
class CameraWaveDetector {
    private var calm: FloatArray? = null
    private var prev: FloatArray? = null
    private var inPass = false
    private var passStart = 0L
    private var lastActive = 0L
    private var firstWaveAt: Long? = null
    private var lastFire = Long.MIN_VALUE / 4

    fun feed(grid: FloatArray, now: Long): Boolean {
        val base = calm
        val before = prev
        if (base == null || before == null) { calm = grid.copyOf(); prev = grid.copyOf(); return false }
        var changed = 0
        var moved = 0
        for (k in grid.indices) {
            val d = kotlin.math.abs(grid[k] - base[k])
            if (d > CELL_DIFF || d > maxOf(8f, base[k] * CELL_FRAC)) changed++
            val m = kotlin.math.abs(grid[k] - before[k])
            if (m > MOTION_CELL && m > before[k] * 0.12f) moved++
        }
        grid.copyInto(before)
        val coverShare = changed.toFloat() / grid.size
        val motionShare = moved.toFloat() / grid.size
        val active = coverShare >= COVER_SHARE || motionShare >= MOTION_SHARE
        if (coverShare < COVER_SHARE) for (k in grid.indices) base[k] = base[k] * 0.9f + grid[k] * 0.1f
        if (active) {
            if (!inPass) { inPass = true; passStart = now }
            lastActive = now
            if (now - passStart > MAX_COVER_MS * 3) { calm = grid.copyOf(); inPass = false; firstWaveAt = null }
            return false
        }
        if (!inPass || now - lastActive < GAP_MS) return false
        inPass = false
        val held = lastActive - passStart
        if (held < MIN_COVER_MS - 33 || held > MAX_COVER_MS) { firstWaveAt = null; return false }
        if (now - lastFire < COOLDOWN_MS) return false
        val first = firstWaveAt
        if (first != null && now - first <= WINDOW_MS + GAP_MS) { firstWaveAt = null; lastFire = now; return true }
        firstWaveAt = passStart
        return false
    }

    companion object {
        const val CELL_DIFF = 18f
        const val CELL_FRAC = 0.28f
        const val COVER_SHARE = 0.3f
        const val MOTION_CELL = 10f
        const val MOTION_SHARE = 0.3f
        const val GAP_MS = 180L
        const val MIN_COVER_MS = 30L
        const val MAX_COVER_MS = 900L
        const val WINDOW_MS = 2_000L
        const val COOLDOWN_MS = 2_500L

        /** 16x12 grid of average brightness from ARGB pixels. */
        fun grid(px: IntArray, w: Int, h: Int, cols: Int = 16, rows: Int = 12): FloatArray {
            val sum = FloatArray(cols * rows)
            val n = IntArray(cols * rows)
            var y = 0
            while (y < h) {
                val gy = minOf(rows - 1, y * rows / h)
                var x = 0
                while (x < w) {
                    val c = px[y * w + x]
                    val k = gy * cols + minOf(cols - 1, x * cols / w)
                    sum[k] += (299 * ((c shr 16) and 0xff) + 587 * ((c shr 8) and 0xff) + 114 * (c and 0xff)) / 1000f
                    n[k]++
                    x += 2
                }
                y += 2
            }
            for (k in sum.indices) sum[k] /= maxOf(1, n[k])
            return sum
        }
    }
}
