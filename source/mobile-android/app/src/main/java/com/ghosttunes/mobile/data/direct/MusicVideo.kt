package com.ghosttunes.mobile.data.direct

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Finding a song's real music video, for the Song / Video switch. A song on YouTube Music is often the
 * "art track" (a video that's just the cover), so like YouTube Music we look for the official music
 * video of the same title by the same artist.
 */
object MusicVideo {
    /** YouTube Music search, "Videos" filter. */
    const val VIDEOS_FILTER = "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"

    data class Result(val id: String, val title: String, val subtitle: String, val official: Boolean)

    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun runsText(e: JsonElement?): String =
        ((e as? JsonObject)?.get("runs") as? JsonArray).orEmpty().joinToString("") { str((it as? JsonObject)?.get("text")).orEmpty() }

    private fun firstString(e: JsonElement?, key: String): String? {
        when (e) {
            is JsonObject -> { str(e[key])?.let { return it }; e.values.forEach { v -> firstString(v, key)?.let { return it } } }
            is JsonArray -> e.forEach { v -> firstString(v, key)?.let { return it } }
            else -> Unit
        }
        return null
    }

    /** Video results of a search, in order. */
    fun results(e: JsonElement): List<Result> {
        val out = mutableListOf<Result>()
        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> {
                    val r = x["musicResponsiveListItemRenderer"] as? JsonObject
                    if (r != null) {
                        val id = str(((r["playlistItemData"] as? JsonObject)?.get("videoId"))) ?: firstString(r, "videoId")
                        val cols = (r["flexColumns"] as? JsonArray).orEmpty().map { runsText((it as? JsonObject)?.get("musicResponsiveListItemFlexColumnRenderer")?.let { c -> (c as JsonObject)["text"] }) }
                        if (id != null && cols.isNotEmpty()) out += Result(id, cols[0], cols.getOrElse(1) { "" }, firstString(r, "musicVideoType") == "MUSIC_VIDEO_TYPE_OMV")
                    } else x.values.forEach(::walk)
                }
                is JsonArray -> x.forEach(::walk)
                else -> Unit
            }
        }
        walk(e)
        return out
    }

    /** Lower case, no "(feat. …)" / "[…]", letters and digits only. */
    fun norm(s: String): String = s.lowercase().replace(Regex("""[(\[].*?[)\]]"""), " ").replace(Regex("""\b(feat|ft)\.?\s.*$"""), " ")
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** Uploads that aren't the real video: lyric videos, visualizers, audio-only, edits, live, covers. */
    private val notTheVideo = Regex(
        """\b(lyrics?|visuali[sz]er|audio|slowed|sped ?up|reverb|8d|karaoke|instrumental|live|remix|cover|nightcore|loop|1 hour)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val officialVideo = Regex("""official (music )?video|music video""", RegexOption.IGNORE_CASE)

    /**
     * The real music video: official, same title, same (first) artist, not a lyric video / visualizer /
     * audio upload / live or remixed version (unless the song itself is one), titles saying "Official
     * Video" first. Null when there isn't one.
     */
    fun pick(results: List<Result>, title: String, artist: String): String? {
        val t = norm(title)
        val a = norm(artist.split(",", "&", " x ", " X ").first())
        if (t.isBlank()) return null
        val songWords = title.lowercase()
        val ok = results.filter { r ->
            val rt = norm(r.title)
            val titleOk = rt == t || rt.startsWith("$t ") || rt.endsWith(" $t") || (t.length >= 4 && rt.contains(t))
            val artistOk = a.isBlank() || a == "unknown artist" || norm(r.subtitle).contains(a) || rt.contains(a)
            val clean = notTheVideo.findAll(r.title).all { songWords.contains(it.value.lowercase()) }
            r.official && titleOk && artistOk && clean
        }
        return (ok.firstOrNull { officialVideo.containsMatchIn(it.title) } ?: ok.firstOrNull())?.id
    }
}
