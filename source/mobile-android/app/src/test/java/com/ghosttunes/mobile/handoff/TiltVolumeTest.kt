package com.ghosttunes.mobile.handoff

import org.junit.Assert.assertEquals
import org.junit.Test

class TiltVolumeTest {
    /** Run a sequence of (roll degrees, for how long) at 50 ms sampling; collect the steps. */
    private fun run(vararg segments: Pair<Float, Long>): List<Int> {
        val t = TiltVolume()
        var now = 0L
        val out = mutableListOf<Int>()
        for ((deg, dur) in segments) {
            val end = now + dur
            while (now < end) { val s = t.feedAngle(deg, now); if (s != 0) out += s; now += 50 }
        }
        return out
    }

    @Test fun `hold right - one step up after a moment, then one every 0_6 s`() {
        assertEquals(listOf(1), run(0f to 500, 35f to 500, 0f to 300))
        assertEquals(listOf(1, 1, 1), run(0f to 300, 35f to 1700, 0f to 300))
    }

    @Test fun `hold left - steps down`() {
        assertEquals(listOf(-1), run(0f to 300, -35f to 500, 0f to 300))
    }

    @Test fun `a quick wobble or a flick does nothing`() {
        assertEquals(emptyList<Int>(), run(0f to 300, 40f to 200, 0f to 300, -40f to 250, 0f to 300))
    }

    @Test fun `a small lean (holding the phone naturally) does nothing`() {
        assertEquals(emptyList<Int>(), run(0f to 300, 18f to 3000, -15f to 3000))
    }

    @Test fun `back to level, then tilt again - a new step`() {
        assertEquals(listOf(1, 1), run(0f to 200, 35f to 450, 0f to 300, 35f to 450, 0f to 200))
    }

    @Test fun `roll angle from the accelerometer`() {
        val t = TiltVolume()
        assertEquals(30f, t.rollDegrees(-4.905f, 9.81f), 0.5f) // right edge down 30°
        assertEquals(-30f, t.rollDegrees(4.905f, 9.81f), 0.5f)
        assertEquals(0, t.feed(0f, 0f, 30f, 0)) // shaking hard: ignored
    }
}
