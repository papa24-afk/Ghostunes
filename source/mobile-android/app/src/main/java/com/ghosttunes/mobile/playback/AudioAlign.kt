package com.ghosttunes.mobile.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where does each part of a song sit inside its music video? Music videos add intros, skits and edits,
 * and repeat choruses, so we compare what's actually playing.
 *
 * Both sounds become a "notes" pattern (how strong each of the 12 notes C..B is, every 100 ms): that
 * tells verses and choruses apart, unlike loudness (which is mostly the beat). The song is cut into 20 s
 * pieces every 10 s, each piece is matched against the video at every believable offset, and the chain
 * of matches that fits together best is chosen (staying on one offset is rewarded, changing costs): that
 * settles repeated choruses and follows the video's edits. Pure math (no Android), tested on the PC with
 * real songs. Same method as checked in the browser on Loyal, Omo Ope, Calm Down and Blinding Lights.
 */
object AudioAlign {
    const val HOP_MS = 100
    private const val FPS = 1000 / HOP_MS
    private const val N = 2048
    const val TARGET_RATE = 11025
    private const val PIECE_S = 20
    private const val STEP_S = 10
    private const val TOP_K = 6
    private const val JUMP_COST = 0.25f
    private const val MAX_BEHIND_S = 30
    private const val EXTRA_AHEAD_S = 40
    const val MIN_SCORE = 0.6f
    const val MIN_MARGIN = 0.08f

    /** Mono samples brought down to ~11 kHz (plenty for notes up to 2.5 kHz) by averaging. */
    class Decimator(sourceRate: Int) {
        private val factor = max(1, (sourceRate / TARGET_RATE.toDouble()).roundToInt())
        val rate = sourceRate / factor
        private var sum = 0f
        private var n = 0
        private var data = FloatArray(1 shl 20)
        var size = 0
            private set
        fun add(sample: Float) {
            sum += sample
            if (++n == factor) {
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = sum / factor
                sum = 0f; n = 0
            }
        }
        fun samples(): FloatArray = data.copyOf(size)
    }

    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t; val u = im[i]; im[i] = im[j]; im[j] = u }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val br = re[b] * cr - im[b] * ci; val bi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - br; im[b] = im[a] - bi
                    re[a] += br; im[a] += bi
                    val t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Notes pattern: per 100 ms, the 12 note strengths (log, centred, unit length). */
    fun chroma(samples: FloatArray, rate: Int): List<FloatArray> {
        val binNote = IntArray(N / 2) { b ->
            val f = b.toDouble() * rate / N
            if (b == 0 || f < 60 || f > 2500) -1 else ((((12 * log2(f / 440)).roundToInt() % 12) + 12 + 9) % 12)
        }
        val hop = rate * HOP_MS / 1000
        val re = FloatArray(N); val im = FloatArray(N)
        val out = ArrayList<FloatArray>()
        var start = 0
        while (start + N <= samples.size) {
            for (i in 0 until N) { re[i] = samples[start + i] * window[i]; im[i] = 0f }
            fft(re, im)
            val c = FloatArray(12)
            for (b in 1 until N / 2) { val k = binNote[b]; if (k >= 0) c[k] += sqrt(re[b] * re[b] + im[b] * im[b]) }
            var mean = 0f
            for (k in 0 until 12) { c[k] = ln(1 + 10 * c[k]); mean += c[k] / 12 }
            var norm = 0f
            for (k in 0 until 12) { c[k] -= mean; norm += c[k] * c[k] }
            norm = sqrt(norm).takeIf { it > 0f } ?: 1f
            for (k in 0 until 12) c[k] /= norm
            out += c
            start += hop
        }
        return out
    }

    /** One stretch of the song and where it is in the video. */
    data class Segment(val songFromMs: Long, val songToMs: Long, val offsetMs: Long)

    /** The song ↔ video map. */
    class SyncMap(val segments: List<Segment>, val score: Float, val margin: Float) {
        /** Offset at this point of the song. */
        fun offsetAt(songMs: Long): Long = (segments.lastOrNull { songMs >= it.songFromMs } ?: segments.first()).offsetMs

        /** Which moment of the song this video moment is, or null in a part that isn't in the song (intro, skit). */
        fun songAt(videoMs: Long): Long? {
            for (s in segments) {
                val song = videoMs - s.offsetMs
                if (song >= s.songFromMs && song < s.songToMs) return song
            }
            return null
        }
    }

    private data class Cand(val off: Int, val score: Float)

    /** Map the song onto the video, or null when the match isn't clear. */
    fun map(song: List<FloatArray>, video: List<FloatArray>): SyncMap? {
        val len = PIECE_S * FPS
        val step = STEP_S * FPS
        if (song.size < len || video.size < len) return null
        val minOff = -MAX_BEHIND_S * FPS
        val maxOff = max(0, video.size - song.size) + EXTRA_AHEAD_S * FPS
        val pieces = ArrayList<Pair<Int, List<Cand>>>()
        var start = 0
        while (start + len <= song.size) {
            val scores = ArrayList<Cand>()
            for (off in minOff..maxOff) {
                val vs = start + off
                if (vs < 0 || vs + len > video.size) continue
                var sum = 0f
                for (i in 0 until len) {
                    val a = song[start + i]; val b = video[vs + i]
                    var d = 0f
                    for (k in 0 until 12) d += a[k] * b[k]
                    sum += d
                }
                scores += Cand(off, sum / len)
            }
            scores.sortByDescending { it.score }
            val cands = ArrayList<Cand>()
            for (c in scores) { if (cands.size >= TOP_K) break; if (cands.all { abs(it.off - c.off) > FPS }) cands += c }
            if (cands.isEmpty()) return null
            pieces += start to cands
            start += step
        }
        // Best chain (Viterbi): total match minus a cost each time the offset changes.
        val total = pieces.map { FloatArray(it.second.size) { -1e9f } }
        val from = pieces.map { IntArray(it.second.size) { -1 } }
        pieces[0].second.forEachIndexed { j, c -> total[0][j] = c.score }
        for (i in 1 until pieces.size) pieces[i].second.forEachIndexed { j, c ->
            pieces[i - 1].second.forEachIndexed { pj, pc ->
                val t = total[i - 1][pj] + c.score - if (abs(c.off - pc.off) > 2) JUMP_COST else 0f
                if (t > total[i][j]) { total[i][j] = t; from[i][j] = pj }
            }
        }
        var j = total.last().indices.maxBy { total.last()[it] }
        val chain = arrayOfNulls<Triple<Int, Cand, Float>>(pieces.size) // start, chosen, margin
        for (i in pieces.indices.reversed()) {
            val cands = pieces[i].second
            val c = cands[j]
            val runner = cands.firstOrNull { abs(it.off - c.off) > FPS }?.score ?: 0f
            chain[i] = Triple(pieces[i].first, c, c.score - runner)
            j = from[i][j]
            if (j < 0 && i > 0) j = 0
        }
        val picked = chain.map { it!! }
        val score = picked.map { it.second.score }.average().toFloat()
        val margin = picked.map { it.third }.average().toFloat()
        if (score < MIN_SCORE || margin < MIN_MARGIN) return null

        // Runs of one offset; a short, unclear blip in the middle takes its neighbours' offset.
        data class Run(var fromIdx: Int, var toIdx: Int, val off: Int, val margins: MutableList<Float>)
        val runs = ArrayList<Run>()
        picked.forEachIndexed { i, (_, c, m) ->
            val last = runs.lastOrNull()
            if (last != null && abs(last.off - c.off) <= 2) { last.toIdx = i; last.margins += m } else runs += Run(i, i, c.off, mutableListOf(m))
        }
        val clean = ArrayList<Run>()
        for (r in runs) {
            val shortAndUnclear = r.toIdx - r.fromIdx < 2 && r.margins.average() < 0.1 && runs.size > 1
            if (shortAndUnclear && clean.isNotEmpty()) clean.last().toIdx = r.toIdx
            else if (clean.isNotEmpty() && abs(clean.last().off - r.off) <= 2) clean.last().toIdx = r.toIdx
            else clean += r
        }
        val stepMs = STEP_S * 1000L
        val segments = clean.mapIndexed { i, r ->
            Segment(
                songFromMs = if (i == 0) 0 else r.fromIdx * stepMs + (PIECE_S * 1000L - stepMs) / 2,
                songToMs = if (i == clean.lastIndex) Long.MAX_VALUE / 4 else (r.toIdx + 1) * stepMs + (PIECE_S * 1000L - stepMs) / 2,
                offsetMs = r.off * HOP_MS.toLong(),
            )
        }
        return SyncMap(segments, score, margin)
    }
}
