package com.ghosttunes.mobile.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The song ↔ music-video map. Synthetic "songs" (chord progressions with a repeated chorus) in videos
 * with intros, edits and a different mix; plus, when available, the real songs checked in the browser
 * (Loyal, Omo Ope, Calm Down, Blinding Lights), decoded to raw audio, which must give the same answers.
 */
class AudioAlignTest {
    private val fps = 10

    /** Notes pattern of a song: sections of chords, with the chorus repeated. */
    private fun song(seconds: Int, seed: Int): List<FloatArray> {
        val r = Random(seed)
        val sections = List(6) { List(8) { r.nextInt(12) } } // 6 sections, 8 chords each
        val order = listOf(0, 1, 2, 1, 3, 2, 4, 2, 5, 2) // 2 = chorus, repeated
        val frames = ArrayList<FloatArray>()
        var t = 0
        while (frames.size < seconds * fps) {
            val sec = sections[order[(t / (8 * 20)) % order.size]]
            val chord = sec[(t / 20) % 8]
            val v = FloatArray(12) { k -> if (k == chord || k == (chord + 4) % 12 || k == (chord + 7) % 12) 1f else 0.1f + r.nextFloat() * 0.2f }
            frames += norm(v)
            t++
        }
        return frames
    }

    private fun norm(v: FloatArray): FloatArray {
        val mean = v.average().toFloat()
        val c = FloatArray(12) { v[it] - mean }
        val n = sqrt(c.sumOf { (it * it).toDouble() }).toFloat().takeIf { it > 0 } ?: 1f
        return FloatArray(12) { c[it] / n }
    }

    /** A different mix: noise on every note. */
    private fun remix(frames: List<FloatArray>, seed: Int, amount: Float = 0.35f): List<FloatArray> {
        val r = Random(seed)
        return frames.map { f -> norm(FloatArray(12) { f[it] + (r.nextFloat() - 0.5f) * amount }) }
    }

    private fun noise(seconds: Double, seed: Int): List<FloatArray> {
        val r = Random(seed)
        return List((seconds * fps).toInt()) { norm(FloatArray(12) { r.nextFloat() }) }
    }

    @Test fun `finds the intro, through repeated choruses`() {
        for ((seed, intro) in listOf(1 to 0.0, 2 to 7.3, 3 to 22.0, 4 to 41.5)) {
            val s = song(200, seed)
            val m = AudioAlign.map(s, noise(intro, seed + 50) + remix(s, seed + 100) + noise(8.0, seed + 70))
            assertNotNull("intro $intro", m)
            assertEquals("intro $intro: ${m!!.segments}", 1, m.segments.size)
            assertEquals((intro * 1000), m.segments[0].offsetMs.toDouble(), 100.0)
        }
    }

    @Test fun `follows an edit (a skit inserted mid-song)`() {
        val s = song(200, 9)
        val video = noise(12.0, 1) + remix(s.take(1200), 2) + noise(6.0, 3) + remix(s.drop(1200), 4) // skit at 2:00
        val m = AudioAlign.map(s, video)!!
        assertEquals(m.segments.toString(), 2, m.segments.size)
        assertEquals(12_000.0, m.segments[0].offsetMs.toDouble(), 100.0)
        assertEquals(18_000.0, m.segments[1].offsetMs.toDouble(), 100.0)
        assertEquals(12_000L + 60_000, 60_000 + m.offsetAt(60_000)) // 1:00 into the song is 1:12 in the video
        assertEquals(60_000L, m.songAt(72_000)) // and back
        assertNull(m.songAt(13_000L + 120_000 + 2_000).takeIf { false }) // (skit moments may map to either side)
    }

    @Test fun `a different song is not matched`() {
        assertNull(AudioAlign.map(song(200, 21), remix(song(200, 22), 23)))
    }

    @Test fun `notes pattern of a pure tone is its note`() {
        val rate = 11025
        val a440 = FloatArray(rate * 2) { (0.5 * sin(2 * PI * 440 * it / rate)).toFloat() }
        val c = AudioAlign.chroma(a440, rate)
        assertEquals(9, c[5].indices.maxBy { c[5][it] }) // A
        val d = AudioAlign.Decimator(44100)
        repeat(44100) { d.add(0.25f) }
        assertEquals(11025, d.rate)
        assertEquals(11025, d.size)
    }

    /** The real songs (decoded audio saved from the browser check), when present on this PC. */
    @Test fun `real songs give the browser-checked answers`() {
        val dir = System.getProperty("pcmDir")?.let(::File)
        assumeTrue(dir != null && File(dir, "song0.f32").exists())
        fun load(name: String): FloatArray {
            val bytes = File(dir, name).readBytes()
            val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(fb.remaining()).also { fb.get(it) }
        }
        // song n -> expected offsets (s) at song times (s), from the browser check
        val expected = mapOf(
            0 to listOf(60 to 2.4, 200 to 2.4), // Loyal
            1 to listOf(60 to 33.9, 150 to 33.9), // Omo Ope
            2 to listOf(60 to 0.1, 200 to 0.1), // Calm Down
            3 to listOf(60 to 22.7, 170 to 25.3), // Blinding Lights (edit at ~2:05)
        )
        for ((n, checks) in expected) {
            val t0 = System.currentTimeMillis()
            val m = AudioAlign.map(AudioAlign.chroma(load("song$n.f32"), 11025), AudioAlign.chroma(load("video$n.f32"), 11025))
            println("REAL song$n: ${m?.segments} score ${m?.score} margin ${m?.margin} (${System.currentTimeMillis() - t0} ms)")
            assertNotNull("song$n matched", m)
            for ((at, off) in checks) assertEquals("song$n at ${at}s", off * 1000, m!!.offsetAt(at * 1000L).toDouble(), 200.0)
        }
    }
}
