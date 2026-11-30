package com.ghosttunes.mobile.handoff

import com.ghosttunes.mobile.handoff.AirGesture.Event
import com.ghosttunes.mobile.handoff.AirGesture.Point
import com.ghosttunes.mobile.handoff.AirGesture.Pose
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class AirGestureTest {
    /** A hand facing the camera, fingers up (open) or curled into the palm (fist), turned and scaled. */
    private fun hand(fist: Boolean, angle: Double = 0.0, scale: Float = 1f, fingersUp: List<Boolean> = listOf(true, true, true, true)): List<Point> {
        val pts = arrayOfNulls<Pair<Float, Float>>(21)
        pts[0] = 0f to 0.3f
        val tx = if (fist) 0.02f else -0.16f
        pts[1] = -0.06f to 0.22f; pts[2] = -0.1f to 0.15f; pts[3] = tx * 0.8f to 0.08f; pts[4] = tx to 0.03f
        val xs = floatArrayOf(-0.075f, -0.025f, 0.025f, 0.075f)
        intArrayOf(5, 9, 13, 17).forEachIndexed { i, mcp ->
            val x = xs[i]
            pts[mcp] = x to 0.1f
            if (fingersUp[i] && !fist) {
                pts[mcp + 1] = x * 1.1f to 0f; pts[mcp + 2] = x * 1.15f to -0.06f; pts[mcp + 3] = x * 1.2f to -0.12f
            } else {
                pts[mcp + 1] = x to 0.05f; pts[mcp + 2] = x to 0.1f; pts[mcp + 3] = x to 0.16f
            }
        }
        val c = cos(angle).toFloat(); val s = sin(angle).toFloat()
        val aspect = 3f / 4f
        // Square units -> picture units (x is stretched by the picture's shape; classifyHand undoes it).
        return pts.map { val (x, y) = it!!; Point(0.5f + (x * c - y * s) * scale / aspect, 0.5f + (x * s + y * c) * scale) }
    }

    @Test fun `fist and open hand are told apart at any angle and size`() {
        for (a in listOf(0.0, 0.6, -0.9, Math.PI / 2, Math.PI)) for (sc in listOf(0.6f, 1f, 1.5f)) {
            assertEquals(Pose.Open, AirGesture.classifyHand((hand(false, a, sc)), 3f / 4f))
            assertEquals(Pose.Fist, AirGesture.classifyHand((hand(true, a, sc)), 3f / 4f))
        }
        assertEquals(Pose.Unknown, AirGesture.classifyHand((hand(false, fingersUp = listOf(true, true, false, false))), 3f / 4f))
    }

    private fun air(vararg segs: Pair<Pose?, Long>): List<Event> {
        val d = AirGestureDetector()
        val out = mutableListOf<Event>()
        var t = 0L
        for ((p, ms) in segs) {
            val end = t + ms
            while (t < end) { val e = d.feed(p, t); if (e != Event.None) out += e; t += 83 }
        }
        return out
    }

    @Test fun `open closing into a fist = grab, a fist opening = drop`() {
        assertEquals(listOf(Event.Grab), air(Pose.Open to 500L, Pose.Unknown to 120L, Pose.Fist to 500L))
        assertEquals(listOf(Event.Release), air(Pose.Fist to 500L, Pose.Open to 500L))
        assertEquals(listOf(Event.Release), air(null to 800L, Pose.Fist to 400L, Pose.Open to 400L)) // carried in from another screen
    }

    @Test fun `a still hand, slow changes and flickers do nothing`() {
        assertEquals(emptyList<Event>(), air(Pose.Open to 8000L))
        assertEquals(emptyList<Event>(), air(Pose.Fist to 8000L))
        assertEquals(emptyList<Event>(), air(Pose.Open to 500L, Pose.Unknown to 1300L, Pose.Fist to 500L))
        assertEquals(emptyList<Event>(), air(Pose.Open to 500L, Pose.Fist to 80L, Pose.Open to 500L))
    }

    @Test fun `grab then open right there = grab, then drop`() {
        assertEquals(listOf(Event.Grab, Event.Release), air(Pose.Open to 400L, Pose.Fist to 1200L, Pose.Open to 400L))
    }

    @Test fun `palm centre`() {
        val p = AirGesture.palmCenter(hand(false))!!
        assertEquals(0.5f + 0.15f, p.y, 0.1f)
        assertEquals(null, AirGesture.palmCenter(null))
    }
}
