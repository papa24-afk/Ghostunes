package com.ghosttunes.mobile.data.net

/**
 * Search/home thumbnails come back at 120px. Rewrites CDN URLs to the size actually drawn,
 * mirroring the server's upgradeArtworkUrl().
 */
object ArtworkUrls {
    enum class Size(val px: Int) { Row(226), Card(544), Hero(1080) }

    private val googleWh = Regex("""=w\d+-h\d+[^?/]*""")
    private val googleS = Regex("""=s\d+[^?/]*""")
    private val ytimg = Regex("""/(default|mqdefault|hqdefault|sddefault|hq720|maxresdefault)\.jpg(\?.*)?$""")

    fun sized(url: String?, size: Size): String {
        if (url.isNullOrBlank()) return ""
        val px = size.px
        return when {
            url.contains("googleusercontent.com") || url.contains("ggpht.com") -> when {
                googleWh.containsMatchIn(url) -> url.replace(googleWh, "=w$px-h$px-l90-rj")
                googleS.containsMatchIn(url) -> url.replace(googleS, "=s$px")
                !url.contains('=') -> "$url=w$px-h$px-l90-rj"
                else -> url
            }
            url.contains("i.ytimg.com/vi/") -> url.replace(ytimg, if (size == Size.Row) "/hqdefault.jpg" else "/maxresdefault.jpg")
            else -> url
        }
    }

    /** What to try when an image fails: the next link in a track's chain, or hqdefault for a missing maxres. */
    private val next = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun fallback(url: String): String? =
        next[url] ?: if (url.contains("maxresdefault.jpg")) url.replace("maxresdefault.jpg", "hqdefault.jpg") else null

    /**
     * A track's artwork with its backups: the sized link, the link as given (https), then the video's
     * own YouTube thumbnail. Returns the first; [fallback] walks the rest when one fails to load.
     */
    fun forTrack(id: String, thumbnail: String?, size: Size): String {
        val raw = thumbnail.orEmpty().trim().let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
            .takeIf { it.startsWith("https://") }.orEmpty()
        val video = if (Regex("""^[\w-]{11}$""").matches(id)) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""
        val chain = listOf(sized(raw, size), raw, fallback(sized(raw, size)).orEmpty(), video).filter { it.isNotBlank() }.distinct()
        if (next.size > 5000) next.clear()
        chain.zipWithNext().forEach { (a, b) -> next.putIfAbsent(a, b) }
        return chain.firstOrNull().orEmpty()
    }

    /** YouTube video thumbnails are 16:9 with letterbox bars; music art is square. */
    fun isVideoFrame(url: String?): Boolean = url?.contains("i.ytimg.com/vi/") == true
}
