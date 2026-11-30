package com.ghosttunes.mobile.data.spotify

import com.ghosttunes.mobile.data.direct.PlaylistImporter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Readers for the answers Spotify's own web player gets (its "pathfinder" queries). Spotify reshapes
 * these now and then, so they look for what they need (a playlist's uri and name, a track's name,
 * artists and length) wherever it sits instead of following one exact path.
 */
object SpotifyPathfinder {
    const val LIBRARY = "libraryV3"
    const val PLAYLIST = "fetchPlaylist"
    const val LIKED = "fetchLibraryTracks"
    const val PROFILE = "profileAttributes"
    const val HOME = "home"

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** Every object in the tree, parents first; [stop] says "this one is a match, don't look inside it". */
    private fun walk(e: JsonElement?, stop: (JsonObject) -> Boolean, visit: (JsonObject) -> Unit) {
        when (e) {
            is JsonObject -> if (stop(e)) visit(e) else e.values.forEach { walk(it, stop, visit) }
            is JsonArray -> e.forEach { walk(it, stop, visit) }
            else -> Unit
        }
    }

    /** First image url inside [e] (Spotify lists the sources small → large or large → small; any will do). */
    fun firstUrl(e: JsonElement?): String {
        var found: String? = null
        fun go(x: JsonElement?) {
            if (found != null) return
            when (x) {
                is JsonObject -> {
                    str(x["url"])?.takeIf { it.startsWith("http") }?.let { found = it; return }
                    x.values.forEach(::go)
                }
                is JsonArray -> x.forEach(::go)
                else -> Unit
            }
        }
        go(e)
        return found.orEmpty()
    }

    /** First number under [key] anywhere in [e] (breadth first, so the outermost wins). */
    fun firstNumber(e: JsonElement?, key: String): Long? {
        val queue = ArrayDeque<JsonElement>().apply { e?.let(::add) }
        while (queue.isNotEmpty()) {
            when (val x = queue.removeFirst()) {
                is JsonObject -> {
                    (x[key] as? JsonPrimitive)?.longOrNull?.let { return it }
                    queue.addAll(x.values)
                }
                is JsonArray -> queue.addAll(x)
                else -> Unit
            }
        }
        return null
    }

    fun errors(e: JsonElement): String? =
        ((e as? JsonObject)?.get("errors") as? JsonArray)?.firstOrNull()?.let { str((it as? JsonObject)?.get("message")) ?: "error" }

    fun profile(e: JsonElement): SpotifyAccountInfo? {
        var out: SpotifyAccountInfo? = null
        walk(e, { str(it["name"]) != null && (it.containsKey("avatar") || it.containsKey("username")) }) {
            if (out == null) out = SpotifyAccountInfo(str(it["name"])!!, firstUrl(it["avatar"]))
        }
        return out
    }

    /** Your saved playlists (folders are opened up; Liked Songs and podcasts are left out). */
    fun playlists(e: JsonElement): List<SpotifyPlaylist> {
        val out = LinkedHashMap<String, SpotifyPlaylist>()
        walk(e, { str(it["uri"])?.startsWith("spotify:playlist:") == true && str(it["name"]) != null }) { o ->
            val id = str(o["uri"])!!.removePrefix("spotify:playlist:")
            val owner = (o["ownerV2"] as? JsonObject)?.let { owner -> var n: String? = null; walk(owner, { str(it["name"]) != null }) { if (n == null) n = str(it["name"]) }; n }
            out.getOrPut(id) {
                SpotifyPlaylist(id, str(o["name"])!!, plain(str(o["description"])).ifBlank { listOfNotNull("Playlist", owner).joinToString(" · ") },
                    firstUrl(o["images"] ?: o["image"] ?: o["coverArt"]))
            }
        }
        return out.values.toList()
    }

    private fun isTrack(o: JsonObject): Boolean {
        if (str(o["name"]) == null) return false
        val type = str(o["__typename"])
        return type == "Track" || (type == null && str(o["uri"])?.startsWith("spotify:track:") == true)
    }

    /** Songs in a playlist or Liked Songs page, in order. */
    fun tracks(e: JsonElement): List<PlaylistImporter.Source> {
        val out = mutableListOf<PlaylistImporter.Source>()
        walk(e, ::isTrack) { o ->
            val artists = mutableListOf<String>()
            walk(o["artists"] ?: o["firstArtist"], { str(it["name"]) != null }) { a -> str(a["name"])?.let(artists::add) }
            val ms = firstNumber(o["trackDuration"] ?: o["duration"], "totalMilliseconds")
                ?: (o["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0
            out += PlaylistImporter.Source(str(o["name"])!!, artists.distinct().joinToString(", "), (ms / 1000).toInt())
        }
        return out
    }

    /** Spotify descriptions carry a little HTML (artist links, &amp;): plain text only. */
    fun plain(v: String?): String = v.orEmpty().replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&#x27;", "'")
        .replace("&#39;", "'").replace("&quot;", "\"").replace(Regex("""\s+"""), " ").trim()

    /** Your Spotify home: each shelf's title and its playlists (radio, mixes, made for you). Empty shelves skipped. */
    fun homeSections(e: JsonElement): List<Pair<String, List<SpotifyPlaylist>>> {
        val out = mutableListOf<Pair<String, List<SpotifyPlaylist>>>()
        walk(e, { it["sectionItems"] is JsonObject }) { o ->
            val data = o["data"] as? JsonObject
            var title = str((data?.get("title") as? JsonObject)?.get("text")) ?: str((o["title"] as? JsonObject)?.get("text")) ?: str(data?.get("title"))
            if (title == null) walk(data ?: o, { str(it["text"]) != null }) { if (title == null) title = str(it["text"]) }
            val items = playlists(o["sectionItems"]!!)
            if (!title.isNullOrBlank() && items.isNotEmpty()) out += title!! to items
        }
        return out
    }

    /** How many items the whole list has (playlist or Liked Songs), when Spotify says. */
    fun total(e: JsonElement): Long? = firstNumber(e, "totalCount")
}
