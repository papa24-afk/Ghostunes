package com.ghosttunes.mobile.data.ytm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import com.ghosttunes.mobile.data.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** A signed-in YouTube Music session, captured from the official Google sign-in page. */
@Serializable
data class YtmSession(val cookie: String, val visitorData: String, val dataSyncId: String = "", val authUser: String = "0")

data class YtmAccountInfo(val name: String, val photo: String)
data class YtmPlaylist(val id: String, val title: String, val subtitle: String, val thumbnail: String)

/** One card on your YouTube Music home: a song, playlist/mix, album or artist. */
data class YtmHomeItem(val kind: String, val id: String, val title: String, val subtitle: String, val thumbnail: String, val track: Track? = null)
data class YtmHomeSection(
    val title: String,
    val items: List<YtmHomeItem>,
    /** The row's "More" link (its full list), when it has one. */
    val moreId: String? = null,
    val moreParams: String? = null,
)

class YtmSessionExpired : IOException("Your YouTube Music sign-in expired. Please sign in again.")

/**
 * Keeps the session encrypted on this phone only (AES-GCM key held by the Android Keystore, never
 * exported). Nothing here is ever sent to the PC or anywhere except YouTube Music itself.
 */
@Singleton
class YtmSessionStore @Inject constructor(private val context: Context, private val json: Json) {
    private val file get() = File(context.filesDir, "ytm-session.bin")
    private val _session = MutableStateFlow(load())
    val session: StateFlow<YtmSession?> = _session

    fun save(s: YtmSession) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(json.encodeToString(YtmSession.serializer(), s).toByteArray())
        file.writeText(Base64.encodeToString(sealed, Base64.NO_WRAP))
        _session.value = s
    }

    /** Sign out: delete the session and the sign-in page's cookies. */
    fun clear() {
        file.delete()
        _session.value = null
        CookieManager.getInstance().apply { removeAllCookies(null); flush() }
    }

    private fun load(): YtmSession? = runCatching {
        if (!file.exists()) return null
        val sealed = Base64.decode(file.readText(), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
        json.decodeFromString(YtmSession.serializer(), String(cipher.doFinal(sealed, 12, sealed.size - 12)))
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private companion object { const val ALIAS = "ghosttunes_ytm_session" }
}

/** Signed-in YouTube Music requests (your playlists, liked songs, account). Direct to YouTube only. */
@Singleton
class YtmClient @Inject constructor(private val store: YtmSessionStore, private val json: Json) {
    // Its own client: never the app's (which can route through the PC or Bluetooth).
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()

    private suspend fun call(endpoint: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonElement = withContext(Dispatchers.IO) {
        val s = store.session.value ?: throw YtmSessionExpired()
        val onBehalf = onBehalfOf(s.dataSyncId)
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX"); put("clientVersion", CLIENT_VERSION); put("hl", "en"); put("gl", "US"); put("visitorData", s.visitorData)
                }
                putJsonObject("user") { if (onBehalf != null) put("onBehalfOfUser", onBehalf) }
            }
            body()
        }
        val req = Request.Builder()
            .url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .apply { signedHeaders(s, System.currentTimeMillis() / 1000).forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(req).execute().use { res ->
            // Only 401 means the sign-in itself expired; 403 can just mean "not for this item" (some mixes).
            if (res.code == 401) throw YtmSessionExpired()
            if (!res.isSuccessful) throw IOException("YouTube Music didn't respond (${res.code})")
            json.parseToJsonElement(res.body!!.string())
        }
    }

    private suspend fun browseAll(browseId: String, maxPages: Int, parse: (JsonElement) -> List<Pair<String, Any>>): List<Any> {
        var page = call("browse") { put("browseId", browseId) }
        val items = LinkedHashMap<String, Any>()
        parse(page).forEach { (id, v) -> items.putIfAbsent(id, v) }
        repeat(maxPages - 1) {
            val token = parseContinuation(page) ?: return items.values.toList()
            page = call("browse") { put("continuation", token) }
            val more = parse(page)
            if (more.isEmpty()) return items.values.toList()
            more.forEach { (id, v) -> items.putIfAbsent(id, v) }
        }
        return items.values.toList()
    }

    suspend fun account(): YtmAccountInfo = parseAccount(call("account/account_menu") {}) ?: YtmAccountInfo("YouTube Music", "")

    /** Your library playlists, Liked Music first. */
    suspend fun playlists(): List<YtmPlaylist> {
        val lists = browseAll("FEmusic_liked_playlists", 5) { j -> parsePlaylists(j).map { it.id to it } }.filterIsInstance<YtmPlaylist>()
        val liked = lists.firstOrNull { it.id == "LM" } ?: YtmPlaylist("LM", "Liked Music", "Auto playlist", "")
        return listOf(liked) + lists.filter { it.id != "LM" }
    }

    /** Songs in one of your playlists ("LM" = Liked Music). */
    suspend fun playlist(id: String): List<Track> {
        if (!id.startsWith("MPRE")) return browseAll("VL$id", 15) { j -> parseTracks(j).map { it.id to it } }.filterIsInstance<Track>()
        // An album: its songs don't list the artist (only the page header does), so fill it in from there.
        val page = call("browse") { put("browseId", id) }
        return withAlbumHeader(parseTracks(page), parseAlbumHeader(page))
    }

    /** A Home row's full list (its "More" page). */
    suspend fun more(section: YtmHomeSection): List<YtmHomeItem> {
        val id = section.moreId ?: return emptyList()
        return parseItems(call("browse") { put("browseId", id); section.moreParams?.let { put("params", it) } })
    }

    /** Your YouTube Music home (Quick picks, mixes, recommendations), up to two pages of shelves. */
    suspend fun home(): List<YtmHomeSection> {
        val first = call("browse") { put("browseId", "FEmusic_home") }
        val sections = parseHome(first).toMutableList()
        parseContinuation(first)?.let { t -> runCatching { sections += parseHome(call("browse") { put("continuation", t) }) } }
        return sections.take(12)
    }

    companion object {
        const val ORIGIN = "https://music.youtube.com"
        const val CLIENT_VERSION = "1.20250310.01.00"
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        fun sapisid(cookie: String): String? =
            Regex("""(?:^|;\s*)(?:__Secure-3PAPISID|SAPISID)=([^;]+)""").find(cookie)?.groupValues?.get(1)

        /** "id||" = your own account; "pageId||userId" = a brand channel. */
        fun onBehalfOf(dataSyncId: String): String? = dataSyncId.split("||").let { if (it.size > 1 && it[1].isNotBlank()) it[0] else null }

        fun signedHeaders(s: YtmSession, ts: Long): Map<String, String> {
            val hash = MessageDigest.getInstance("SHA-1").digest("$ts ${sapisid(s.cookie)} $ORIGIN".toByteArray()).joinToString("") { "%02x".format(it) }
            return mapOf(
                "User-Agent" to UA, "Origin" to ORIGIN, "X-Origin" to ORIGIN, "Referer" to "$ORIGIN/",
                "Cookie" to s.cookie, "Authorization" to "SAPISIDHASH ${ts}_$hash",
                "X-Goog-AuthUser" to s.authUser.ifBlank { "0" }, "X-Goog-Visitor-Id" to s.visitorData,
                "X-Youtube-Client-Name" to "67", "X-Youtube-Client-Version" to CLIENT_VERSION,
            )
        }
    }
}

// ------------------------------------------------------------------------------------- parsing
// Same approach as the desktop: walk the whole response and pick out the renderers we know.

private fun walk(node: JsonElement?, visit: (String, JsonElement) -> Boolean) {
    when (node) {
        is JsonArray -> node.forEach { walk(it, visit) }
        is JsonObject -> node.forEach { (k, v) -> if (visit(k, v)) walk(v, visit) }
        else -> Unit
    }
}

private fun JsonElement?.obj(key: String): JsonElement? = (this as? JsonObject)?.get(key)
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun text(t: JsonElement?): String =
    (t.obj("runs") as? JsonArray)?.joinToString("") { it.obj("text").str().orEmpty() } ?: t.obj("simpleText").str().orEmpty()

private fun bestThumb(node: JsonElement?): String {
    var url = ""
    walk(node) { k, v -> if (k == "thumbnails" && v is JsonArray && v.isNotEmpty()) url = v.last().obj("url").str().orEmpty(); true }
    return url
}

private fun pageType(run: JsonElement): String? =
    run.obj("navigationEndpoint").obj("browseEndpoint").obj("browseEndpointContextSupportedConfigs")
        .obj("browseEndpointContextMusicConfig").obj("pageType").str()

internal fun parsePlaylists(root: JsonElement): List<YtmPlaylist> {
    val out = LinkedHashMap<String, YtmPlaylist>()
    walk(root) { k, v ->
        if (k != "musicTwoRowItemRenderer") return@walk true
        val browseId = v.obj("navigationEndpoint").obj("browseEndpoint").obj("browseId").str().orEmpty()
        if (browseId.startsWith("VL")) {
            val id = browseId.removePrefix("VL")
            out.putIfAbsent(id, YtmPlaylist(id, text(v.obj("title")), text(v.obj("subtitle")), bestThumb(v.obj("thumbnailRenderer"))))
        }
        false
    }
    return out.values.toList()
}

internal fun parseTracks(root: JsonElement): List<Track> {
    val out = LinkedHashMap<String, Track>()
    walk(root) { k, v ->
        if (k != "musicResponsiveListItemRenderer") return@walk true
        var videoId = v.obj("playlistItemData").obj("videoId").str().orEmpty()
        if (videoId.isEmpty()) walk(v) { kk, vv -> if (videoId.isEmpty() && kk == "watchEndpoint") videoId = vv.obj("videoId").str().orEmpty(); videoId.isEmpty() }
        if (videoId.isNotEmpty() && videoId !in out) {
            val cols = (v.obj("flexColumns") as? JsonArray).orEmpty().map { it.obj("musicResponsiveListItemFlexColumnRenderer").obj("text") }
            val runs = (cols.getOrNull(1).obj("runs") as? JsonArray).orEmpty()
            val artists = runs.filter { pageType(it) == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.obj("text").str().orEmpty() }
            val album = runs.firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.obj("text").str().orEmpty()
            val duration = text((v.obj("fixedColumns") as? JsonArray)?.firstOrNull().obj("musicResponsiveListItemFixedColumnRenderer").obj("text"))
            out[videoId] = Track(
                id = videoId,
                title = text(cols.getOrNull(0)).ifBlank { "Unknown title" },
                artist = (if (artists.isNotEmpty()) artists.joinToString(", ") else runs.firstOrNull().obj("text").str()).orEmpty().ifBlank { "Unknown Artist" },
                album = album,
                duration = duration,
                durationSeconds = duration.split(":").fold(0) { acc, p -> acc * 60 + (p.toIntOrNull() ?: 0) },
                thumbnail = bestThumb(v.obj("thumbnail")).ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
            )
        }
        false
    }
    return out.values.toList()
}

data class YtmAlbumHeader(val title: String, val artist: String, val cover: String)

/** An album page's header: its title, artist ("Kanye West") and cover. */
internal fun parseAlbumHeader(root: JsonElement): YtmAlbumHeader? {
    var h: JsonElement? = null
    walk(root) { k, v -> if (h == null && (k == "musicResponsiveHeaderRenderer" || k == "musicDetailHeaderRenderer")) h = v; h == null }
    val header = h ?: return null
    var artist = text(header.obj("straplineTextOne"))
    if (artist.isBlank()) {
        val runs = (header.obj("subtitle").obj("runs") as? JsonArray).orEmpty()
        artist = runs.filter { pageType(it) == "MUSIC_PAGE_TYPE_ARTIST" }.joinToString(", ") { it.obj("text").str().orEmpty() }
    }
    var cover = ""
    walk(header) { k, v -> if (cover.isEmpty() && k == "thumbnail") cover = bestThumb(v); cover.isEmpty() }
    return YtmAlbumHeader(text(header.obj("title")), artist, cover)
}

/** Album songs get the album's artist, title and cover where their own row has none. */
internal fun withAlbumHeader(tracks: List<Track>, header: YtmAlbumHeader?): List<Track> {
    if (header == null) return tracks
    return tracks.map { t ->
        t.copy(
            artist = if (t.artist == "Unknown Artist" && header.artist.isNotBlank()) header.artist else t.artist,
            album = t.album.ifBlank { header.title },
            thumbnail = if (t.thumbnail.contains("i.ytimg.com/vi/") && header.cover.isNotBlank()) header.cover else t.thumbnail,
        )
    }
}

internal fun parseContinuation(root: JsonElement): String? {
    var token: String? = null
    walk(root) { k, v ->
        if (token == null) {
            if (k == "continuationCommand") token = v.obj("token").str()
            else if (k == "nextContinuationData") token = v.obj("continuation").str()
        }
        token == null
    }
    return token
}

internal fun parseAccount(root: JsonElement): YtmAccountInfo? {
    var account: YtmAccountInfo? = null
    walk(root) { k, v ->
        if (account == null && k == "activeAccountHeaderRenderer") account = YtmAccountInfo(text(v.obj("accountName")), bestThumb(v.obj("accountPhoto")))
        account == null
    }
    return account
}

/** One Home item (a song, playlist, album or artist card or row), or null for anything else. */
private fun homeItem(c: JsonElement?): YtmHomeItem? {
    val two = c.obj("musicTwoRowItemRenderer")
    val row = c.obj("musicResponsiveListItemRenderer")
    if (two != null) {
        val nav = two.obj("navigationEndpoint")
        val browseId = nav.obj("browseEndpoint").obj("browseId").str().orEmpty()
        val videoId = nav.obj("watchEndpoint").obj("videoId").str()
        val t = text(two.obj("title")); val sub = text(two.obj("subtitle")); val thumb = bestThumb(two.obj("thumbnailRenderer"))
        return when {
            browseId.startsWith("VL") -> YtmHomeItem("playlist", browseId.removePrefix("VL"), t, sub, thumb)
            browseId.startsWith("MPRE") -> YtmHomeItem("album", browseId, t, sub, thumb)
            browseId.startsWith("UC") -> YtmHomeItem("artist", browseId, t, sub, thumb)
            videoId != null -> YtmHomeItem("song", videoId, t, sub, thumb,
                Track(id = videoId, title = t, artist = sub.split(" • ").last(), thumbnail = thumb.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }))
            else -> null
        }
    }
    if (row != null) {
        return parseTracks(kotlinx.serialization.json.buildJsonObject { put("x", kotlinx.serialization.json.buildJsonObject { put("musicResponsiveListItemRenderer", row) }) })
            .firstOrNull()?.let { YtmHomeItem("song", it.id, it.title, it.artist, it.thumbnail, it) }
    }
    return null
}

internal fun parseHome(root: JsonElement): List<YtmHomeSection> {
    val out = mutableListOf<YtmHomeSection>()
    walk(root) { k, v ->
        if (k != "musicCarouselShelfRenderer" && k != "musicImmersiveCarouselShelfRenderer") return@walk true
        val header = v.obj("header").let { it.obj("musicCarouselShelfBasicHeaderRenderer") ?: it.obj("musicImmersiveCarouselShelfBasicHeaderRenderer") }
        val title = text(header.obj("title"))
        val items = (v.obj("contents") as? JsonArray).orEmpty().mapNotNull(::homeItem)
        val more = header.obj("moreContentButton").obj("buttonRenderer").obj("navigationEndpoint").obj("browseEndpoint")
        if (title.isNotBlank() && items.isNotEmpty()) out += YtmHomeSection(title, items, more.obj("browseId").str(), more.obj("params").str())
        false
    }
    return out
}

/** Every item on a row's full list page ("More"), in order. */
internal fun parseItems(root: JsonElement): List<YtmHomeItem> {
    val out = LinkedHashMap<String, YtmHomeItem>()
    walk(root) { k, v ->
        if (k != "musicTwoRowItemRenderer" && k != "musicResponsiveListItemRenderer") return@walk true
        homeItem(kotlinx.serialization.json.buildJsonObject { put(k, v) })?.let { out.putIfAbsent("${it.kind}:${it.id}", it) }
        false
    }
    return out.values.toList()
}
