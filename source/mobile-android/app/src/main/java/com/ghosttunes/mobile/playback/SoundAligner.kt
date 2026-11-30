package com.ghosttunes.mobile.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import com.ghosttunes.mobile.data.direct.DirectSource
import com.ghosttunes.mobile.data.direct.YouTubeStreamInterceptor
import okhttp3.Request
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Maps a song onto its music video by comparing their sound (see [AudioAlign]): both sounds, at low
 * quality (about 1-1.5 MB each), are decoded on the phone and matched by the notes playing. The map says
 * where every part of the song is in the video (intros, skits and edits included). Remembered per pair.
 */
@Singleton
class SoundAligner @Inject constructor(private val context: Context, private val direct: DirectSource) {
    private val known = ConcurrentHashMap<String, AudioAlign.SyncMap>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val http by lazy {
        direct.client.newBuilder().readTimeout(30, TimeUnit.SECONDS).addInterceptor(YouTubeStreamInterceptor()).build()
    }

    /** The song → video map, or null when it can't be told. */
    fun map(songId: String, videoId: String): AudioAlign.SyncMap? {
        val key = "$songId>$videoId"
        known[key]?.let { return it }
        if (key in failed) return null
        val dir = File(context.cacheDir, "align").apply { mkdirs() }
        val songFile = File(dir, "$songId.s")
        val videoFile = File(dir, "$videoId.v")
        return try {
            fetchStart(songId, MAX_SECONDS, songFile)
            fetchStart(videoId, MAX_SECONDS, videoFile)
            val t0 = System.currentTimeMillis()
            val m = AudioAlign.map(notes(songFile), notes(videoFile))
            Log.i(TAG, "song $songId in video $videoId: ${m?.segments} score ${m?.score} margin ${m?.margin} (${System.currentTimeMillis() - t0} ms)")
            if (m == null) { failed += key; null } else { known[key] = m; m }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't map $songId in $videoId", e)
            failed += key
            null
        } finally {
            songFile.delete()
            videoFile.delete()
        }
    }

    private fun notes(file: File): List<FloatArray> {
        val d = decode(file, MAX_SECONDS)
        return AudioAlign.chroma(d.samples(), d.rate)
    }

    /** The first [seconds] of a YouTube audio stream (low quality), in 512 KB pieces. */
    private fun fetchStart(id: String, seconds: Int, out: File) {
        val s = direct.stream(id, lowQuality = true)
        val bitrate = (if (s.bitrate > 0) s.bitrate else 160_000).toLong()
        var want = bitrate / 8 * seconds * 115 / 100 + 64 * 1024
        if (s.contentLength > 0) want = minOf(want, s.contentLength)
        out.outputStream().use { o ->
            var offset = 0L
            while (offset < want) {
                val end = minOf(offset + 512 * 1024, want) - 1
                http.newCall(Request.Builder().url(s.url).header("Range", "bytes=$offset-$end").build()).execute().use { r ->
                    if (r.code != 206 && r.code != 200) error("HTTP ${r.code}")
                    val bytes = r.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty()) return
                    o.write(bytes)
                    offset += bytes.size
                    if (r.code == 200) return
                }
            }
        }
    }

    /** Decode an audio file (up to [seconds], or where a cut-off file ends) to ~11 kHz mono. */
    private fun decode(file: File, seconds: Int): AudioAlign.Decimator {
        val ex = MediaExtractor()
        ex.setDataSource(file.path)
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        var env = AudioAlign.Decimator(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        var floats = false
        val info = MediaCodec.BufferInfo()
        val maxUs = seconds * 1_000_000L
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = runCatching { ex.readSampleData(codec.getInputBuffer(i)!!, 0) }.getOrDefault(-1) // a cut-off file just ends
                        if (n < 0 || ex.sampleTime > maxUs) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    floats = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    if (env.size == 0) env = AudioAlign.Decimator(f.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    if (floats) {
                        val fb = buf.asFloatBuffer()
                        while (fb.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += fb.get() }; env.add(sum / channels) }
                    } else {
                        val sb = buf.asShortBuffer()
                        while (sb.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += sb.get() / 32768f }; env.add(sum / channels) }
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            ex.release()
        }
        return env
    }

    companion object {
        private const val TAG = "SoundAligner"
        /** Enough for nearly every song and its video (longer ones are matched on their first 8 minutes). */
        private const val MAX_SECONDS = 480
    }
}
