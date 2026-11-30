package com.ghosttunes.mobile.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * Simulated playback: the song's position arrives every 250 ms (up to 150 ms late), the video takes
 * 3 s to start and freezes for 1.2 s after every jump. The video must lock on with very few jumps (each
 * jump is a visible stutter) and then stay within a fraction of a second of the music.
 */
class VideoSyncTest {
    private class FakeVideo(var pos: Long, var frozenUntil: Long) {
        var speed = 1f
        fun advance(now: Long, dt: Long) { if (now >= frozenUntil) pos += (dt * speed).toLong() }
        fun buffering(now: Long) = now < frozenUntil
    }

    private data class Result(val seeks: Int, val maxDriftAfterLock: Long, val minSpeed: Float, val maxSpeed: Float)

    private fun simulate(
        seconds: Int, offsetMs: Long = 0, scrubAt: Long? = null, scrubTo: Long = 0, seed: Int = 1,
        seekCostMs: Long = 1_200, stallEveryMs: Long = 0, stallMs: Long = 0,
    ): Result {
        val rnd = Random(seed)
        val clock = MusicClock()
        val sync = VideoSync()
        var music = 0L
        var now = 0L
        val video = FakeVideo(pos = offsetMs, frozenUntil = 3_000)
        var seeks = 0
        var maxDrift = 0L
        var minSpeed = 1f
        var maxSpeed = 1f
        var lastLock = 0L
        val dt = 50L
        while (now < seconds * 1000L) {
            now += dt
            music += dt
            if (scrubAt != null && now == scrubAt) { music = scrubTo; lastLock = now }
            if (stallEveryMs > 0 && now % stallEveryMs == 0L) video.frozenUntil = maxOf(video.frozenUntil, now + stallMs)
            video.advance(now, dt)
            if (now % 250 == 0L) clock.report((music - rnd.nextLong(0, 150)).coerceAtLeast(0), now, playing = true)
            if (now % 500 == 0L) {
                val target = clock.estimate(now, playing = true) + offsetMs
                when (val a = sync.step(video.pos, target, video.buffering(now), now)) {
                    is VideoSync.Action.Seek -> { seeks++; video.pos = a.toMs; video.frozenUntil = now + seekCostMs }
                    is VideoSync.Action.Speed -> { video.speed = a.speed; minSpeed = minOf(minSpeed, a.speed); maxSpeed = maxOf(maxSpeed, a.speed) }
                    VideoSync.Action.None -> Unit
                }
            }
            // After locking on (20 s after start or a scrub), the video must stay close to the music.
            if (now - lastLock > 20_000) maxDrift = maxOf(maxDrift, abs(music + offsetMs - video.pos))
        }
        return Result(seeks, maxDrift, minSpeed, maxSpeed)
    }

    @Test fun `locks on with at most one jump and stays in step`() {
        for (seed in 1..20) {
            val r = simulate(180, seed = seed)
            assertTrue("seeks=${r.seeks} (seed $seed)", r.seeks <= 1)
            assertTrue("drift=${r.maxDriftAfterLock} ms (seed $seed)", r.maxDriftAfterLock < 250)
            assertTrue("speed ${r.minSpeed}..${r.maxSpeed}", r.minSpeed >= 0.92f && r.maxSpeed <= 1.08f)
        }
    }

    @Test fun `music video with an intro (offset) stays in step`() {
        val r = simulate(180, offsetMs = 8_000)
        assertTrue("seeks=${r.seeks}", r.seeks <= 1)
        assertTrue("drift=${r.maxDriftAfterLock}", r.maxDriftAfterLock < 250)
    }

    @Test fun `skipping in the song costs exactly one more jump`() {
        val r = simulate(180, scrubAt = 60_000, scrubTo = 150_000)
        assertTrue("seeks=${r.seeks}", r.seeks <= 2)
        assertTrue("drift=${r.maxDriftAfterLock}", r.maxDriftAfterLock < 250)
    }

    @Test fun `slow network (10 s per jump, stalls every 20 s) doesn't cause a jump loop`() {
        val r = simulate(180, seekCostMs = 10_000, stallEveryMs = 20_000, stallMs = 3_000)
        assertTrue("seeks=${r.seeks}", r.seeks <= 6) // the old rule jumped every few seconds
    }

    @Test fun `with the video's sound playing, speed never changes (it would be heard)`() {
        val sync = VideoSync(nudge = false)
        assertEquals(VideoSync.Action.None, sync.step(10_000, 10_900, false, 0)) // 0.9 s off: leave it
        assertEquals(VideoSync.Action.Seek(20_350), sync.step(10_000, 20_000, false, 1_000)) // a skip: jump once
        assertEquals(VideoSync.Action.None, sync.step(19_000, 25_000, false, 2_000)) // cooling down
    }

    @Test fun `late, uneven position reports don't cause jumps`() {
        val clock = MusicClock()
        clock.report(10_000, 0, true)
        clock.report(10_050, 300, true) // 250 ms late: jitter, ignored
        assertEquals(10_300, clock.estimate(300, true))
        clock.report(60_000, 600, true) // a real skip: follows it
        assertEquals(60_000, clock.estimate(600, true))
        clock.report(60_100, 900, false) // paused: holds
        assertEquals(60_100, clock.estimate(5_000, false))
    }
}
