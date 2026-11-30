package com.ghosttunes.mobile.data.direct

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Live check of the Song / Video switch from this machine: song → official music video → video-only
 * stream → real MP4 bytes, fetched exactly the way the phone's video player fetches them.
 * Skipped unless run with -Dprobe=1 (needs internet).
 */
class VideoProbeTest {
    @Test
    fun songToPlayableMusicVideo() {
        assumeTrue(System.getProperty("probe") == "1")
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
        val src = DirectSource(OkHttpClient(), json)
        val player = OkHttpClient.Builder().addInterceptor(YouTubeStreamInterceptor()).build()
        for ((title, artist) in listOf("Bounce" to "Ruger", "Loyal (feat. Lil Wayne & Tyga)" to "Chris Brown", "FUN" to "Rema")) {
            val t0 = System.currentTimeMillis()
            val id = src.musicVideoId(title, artist)
            println("VIDEO ID  $title — $artist -> $id  (${System.currentTimeMillis() - t0} ms)")
            assertNotNull("music video found for $title", id)
            val t1 = System.currentTimeMillis()
            val url = src.videoStream(id!!)
            println("STREAM    ${url?.substringAfter("//")?.substringBefore("/")} itag=${url?.substringAfter("itag=")?.substringBefore("&")}  (${System.currentTimeMillis() - t1} ms)")
            assertNotNull("video stream for $id", url)
            // The music video's own sound (Video mode plays it so picture and sound always match).
            val t3 = System.currentTimeMillis()
            val audio = src.stream(id)
            player.newCall(Request.Builder().url(audio.url).header("Range", "bytes=0-65535").build()).execute().use { r ->
                val bytes = r.body?.bytes() ?: ByteArray(0)
                println("SOUND     ${audio.mimeType} ${audio.bitrate} bps -> HTTP ${r.code}, ${bytes.size} bytes  (${System.currentTimeMillis() - t3} ms)")
                assertTrue("HTTP ${r.code}", r.code in 200..299)
                assertEquals(65536, bytes.size)
            }
            for (range in listOf("bytes=0-65535", "bytes=500000-565535")) {
                val t2 = System.currentTimeMillis()
                player.newCall(Request.Builder().url(url!!).header("Range", range).build()).execute().use { r ->
                    val bytes = r.body?.bytes() ?: ByteArray(0)
                    println("FETCH     $range -> HTTP ${r.code}, ${bytes.size} bytes, ${r.header("Content-Type")}  (${System.currentTimeMillis() - t2} ms)")
                    assertTrue("HTTP ${r.code}", r.code in 200..299)
                    assertEquals(65536, bytes.size)
                    if (range.startsWith("bytes=0-")) assertEquals("ftyp", String(bytes, 4, 4))
                }
            }
        }
    }

    /** Many real songs: how many get their real music video, playable on the phone. */
    @Test
    fun manySongsGetTheirRealVideo() {
        assumeTrue(System.getProperty("probe") == "1")
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
        val src = DirectSource(OkHttpClient(), json)
        val player = OkHttpClient.Builder().addInterceptor(YouTubeStreamInterceptor()).build()
        val songs = listOf(
            "Omo Ope (feat. Olamide)" to "Asake", "Good Morning" to "Kanye West", "Stronger" to "Kanye West",
            "Essence (feat. Tems)" to "Wizkid", "Calm Down" to "Rema", "Last Last" to "Burna Boy", "Rush" to "Ayra Starr",
            "Blinding Lights" to "The Weeknd", "HUMBLE." to "Kendrick Lamar", "God's Plan" to "Drake",
            "XO Tour Llif3" to "Lil Uzi Vert", "Halo" to "Beyoncé", "Shape of You" to "Ed Sheeran", "Flowers" to "Miley Cyrus",
            "Unavailable (feat. Musa Keys)" to "Davido", "Ojuelegba" to "Wizkid", "Loyal (feat. Lil Wayne & Tyga)" to "Chris Brown",
            "Peru" to "Fireboy DML", "Kwaku the Traveller" to "Black Sherif", "Love Nwantiti (ah ah ah)" to "CKay",
        )
        var found = 0
        var playable = 0
        for ((title, artist) in songs) {
            val id = runCatching { src.musicVideoId(title, artist) }.getOrNull()
            var ok = false
            if (id != null) {
                found++
                val url = runCatching { src.videoStream(id) }.getOrNull()
                if (url != null) runCatching {
                    player.newCall(Request.Builder().url(url).header("Range", "bytes=0-65535").build()).execute().use { r ->
                        ok = r.code in 200..299 && (r.body?.bytes()?.size ?: 0) == 65536
                    }
                }
                if (ok) playable++
            }
            println("VIDEO  ${if (ok) "OK  " else if (id != null) "NOPLAY" else "NONE"}  $title — $artist -> ${id ?: "-"}")
        }
        println("SUMMARY found $found/${songs.size}, playable $playable/${songs.size}")
        assertTrue("found $found of ${songs.size}", found >= songs.size * 8 / 10)
        assertEquals(found, playable)
    }

    /** Saves real song + music-video sound (low quality) for checking the sound matcher in a browser. */
    @Test
    fun saveSoundPairs() {
        assumeTrue(System.getProperty("probe") == "1" && System.getProperty("pairsDir") != null)
        val dir = java.io.File(System.getProperty("pairsDir")).apply { mkdirs() }
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
        val src = DirectSource(OkHttpClient(), json)
        val http = OkHttpClient.Builder().addInterceptor(YouTubeStreamInterceptor()).build()
        fun save(id: String, file: java.io.File) {
            val s = src.stream(id, lowQuality = true)
            var offset = 0L
            file.outputStream().use { o ->
                while (s.contentLength < 0 || offset < s.contentLength) {
                    val end = if (s.contentLength > 0) minOf(offset + (1 shl 20), s.contentLength) - 1 else offset + (1 shl 20) - 1
                    http.newCall(Request.Builder().url(s.url).header("Range", "bytes=$offset-$end").build()).execute().use { r ->
                        val b = r.body?.bytes() ?: ByteArray(0)
                        o.write(b); offset += b.size
                        if (b.isEmpty() || r.code == 200) return
                    }
                }
            }
        }
        val pairs = listOf("Loyal" to "Chris Brown", "Omo Ope" to "Asake", "Calm Down" to "Rema", "Blinding Lights" to "The Weeknd")
        val index = StringBuilder("[")
        for ((n, pair) in pairs.withIndex()) {
            val (title, artist) = pair
            val song = src.songs("$title $artist", 5).firstOrNull { it.title.contains(title, true) } ?: continue
            val video = src.musicVideoId(song.title, song.artist) ?: continue
            if (video == song.id) continue
            save(song.id, java.io.File(dir, "song$n.bin"))
            save(video, java.io.File(dir, "video$n.bin"))
            println("PAIR $n ${song.title} — ${song.artist}: song ${song.id} (${song.durationSeconds}s) video $video")
            if (index.length > 1) index.append(",")
            index.append("{\"n\":$n,\"title\":\"${song.title.replace("\"", "")}\",\"song\":\"${song.id}\",\"video\":\"$video\"}")
        }
        java.io.File(dir, "pairs.json").writeText(index.append("]").toString())
    }
}
