package com.ghosttunes.mobile.handoff

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveDetectorTest {
    /**
     * Plays a script of (near?, for how many ms) as proximity changes, starting with a calm "far"
     * reading (the one Android sends on register) unless [startNear]. Returns the times it fired.
     */
    private fun run(vararg steps: Pair<Boolean, Long>, startNear: Boolean = false, d: WaveDetector = WaveDetector()): List<Long> {
        var now = 0L
        val fired = mutableListOf<Long>()
        if (d.feed(startNear, now)) fired += now
        if (!startNear) now += 1_000 // phone resting on the table, sensor clear
        for ((near, ms) in steps) {
            if (d.feed(near, now)) fired += now
            now += ms
        }
        return fired
    }

    private val wave = arrayOf(true to 120L, false to 200L)

    @Test fun `two quick waves fire once`() {
        assertEquals(1, run(*wave, *wave).size)
    }

    @Test fun `one wave does nothing`() {
        assertEquals(0, run(*wave, false to 3_000L).size)
    }

    @Test fun `staying near (pocket, call at your face) does nothing`() {
        assertEquals(0, run(true to 30_000L, false to 500L).size)
        assertEquals(0, run(true to 30_000L, false to 500L, startNear = true).size)
    }

    @Test fun `out of the pocket then one wave does nothing, a calm far is needed first`() {
        // Long near (pocket) -> far -> quick near (hand) right away: not a pair.
        assertEquals(0, run(true to 5_000L, false to 100L, true to 100L, false to 100L).size)
    }

    @Test fun `slow waves do nothing`() {
        // Each hand-over too long (1.2 s) ...
        assertEquals(0, run(true to 1_200L, false to 300L, true to 1_200L, false to 300L).size)
        // ... or the two waves too far apart (2.5 s).
        assertEquals(0, run(*wave, false to 2_300L, *wave).size)
    }

    @Test fun `a flicker (sensor glitch) is not a wave`() {
        assertEquals(0, run(true to 10L, false to 100L, true to 10L, false to 200L).size)
    }

    @Test fun `cooldown - another double wave right after does nothing, later it works again`() {
        val d = WaveDetector()
        val fired = run(*wave, *wave, false to 600L, *wave, *wave, false to 5_000L, *wave, *wave, d = d)
        assertEquals(2, fired.size)
    }

    @Test fun `three quick waves fire only once`() {
        assertEquals(1, run(*wave, *wave, *wave).size)
    }
}
