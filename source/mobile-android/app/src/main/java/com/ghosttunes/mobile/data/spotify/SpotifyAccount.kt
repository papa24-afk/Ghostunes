package com.ghosttunes.mobile.data.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.ghosttunes.mobile.data.direct.PlaylistImporter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class SpotifyAccountInfo(val name: String, val photo: String)
data class SpotifyPlaylist(val id: String, val title: String, val subtitle: String, val thumbnail: String)

class SpotifySignedOut : IOException("Your Spotify sign-in expired. Please sign in again.")

/**
 * Spotify account on this phone. You sign in on Spotify's own page; its session cookie stays in this
 * app's private browser storage.
 *
 * Spotify throttles its public Web API for the web player's token ("didn't respond (429)"), so we read
 * your library the way Spotify's own web player does: we open the player invisibly, note the requests
 * it makes for itself (your profile, library, a playlist, Liked Songs), and send the same requests
 * with our own playlist / page numbers. The token and request details stay in memory (the request
 * shapes, which hold nothing personal, are remembered so this is quicker next time). Nothing is sent
 * anywhere except Spotify (and song searches to YouTube for playback).
 */
@Singleton
class SpotifyAccount @Inject constructor(private val context: Context, private val json: Json) {
    // Its own client (never the app's, which can route through the PC or Bluetooth).
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val prefs = context.getSharedPreferences("spotify_web", Context.MODE_PRIVATE)
    private val _signedIn = MutableStateFlow(hasSession())
    val signedIn: StateFlow<Boolean> = _signedIn
    @Volatile private var token: String? = null
    @Volatile private var tokenExpiresAt = 0L
    @Volatile private var clientToken: String? = null
    @Volatile private var appVersion: String? = null
    private val lock = Mutex()

    /** How the web player asks for each thing: address, method and request body (with its variables). */
    private data class Template(val url: String, val method: String, val body: JsonObject)
    private val templates = ConcurrentHashMap<String, Template>()

    init {
        ALL_OPS.forEach { op ->
            prefs.getString("tpl_$op", null)?.let { runCatching { templateFrom(json.parseToJsonElement(it) as JsonObject) }.getOrNull() }?.let { templates[op] = it }
        }
    }

    fun hasSession(): Boolean = CookieManager.getInstance().getCookie(OPEN_URL).orEmpty().contains("sp_dc=")
    fun onSignedIn() { _signedIn.value = hasSession(); token = null; lastWatch = 0L }

    fun signOut() {
        CookieManager.getInstance().apply {
            setCookie(OPEN_URL, "sp_dc=; Max-Age=0; Path=/; Domain=.spotify.com; Secure")
            setCookie(OPEN_URL, "sp_key=; Max-Age=0; Path=/; Domain=.spotify.com; Secure")
            flush()
        }
        token = null
        clientToken = null
        lastWatch = 0L
        _signedIn.value = false
    }

    private fun tokenFresh() = token != null && System.currentTimeMillis() < tokenExpiresAt - 60_000

    /** A fresh token, and the web player's request for [op] if we don't know it yet. */
    private suspend fun ensure(op: String?): String = lock.withLock {
        if (tokenFresh() && (op == null || (templates.containsKey(op) && clientToken != null))) return token!!
        // Already looked this token's lifetime and Spotify didn't show it: don't make you wait again.
        if (tokenFresh() && System.currentTimeMillis() - lastWatch < 15 * 60_000) return token!!
        if (!hasSession()) { _signedIn.value = false; throw SpotifySignedOut() }
        val wanted = ALL_OPS.filterNot { templates.containsKey(it) }.toSet()
        lastWatch = System.currentTimeMillis()
        withTimeoutOrNull(45_000) { watchWebPlayer(wanted) }
        if (anonymous) { signOut(); throw SpotifySignedOut() }
        token ?: throw IOException("Spotify didn't respond. Check your connection and try again.")
    }

    @Volatile private var anonymous = false
    @Volatile private var lastWatch = 0L
    @Volatile private var homeShelves = 0

    /** One request the web player made (from the page script below). */
    private fun onCaptured(raw: String) {
        val c = runCatching { json.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: return
        val url = (c["url"] as? JsonPrimitive)?.contentOrNull ?: return
        val headers = (c["headers"] as? JsonObject).orEmpty().mapKeys { it.key.lowercase() }.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val text = (c["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (url.contains("/api/token")) {
            val o = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
            val t = (o["accessToken"] as? JsonPrimitive)?.contentOrNull ?: return
            anonymous = (o["isAnonymous"] as? JsonPrimitive)?.booleanOrNull ?: false
            token = t
            tokenExpiresAt = (o["accessTokenExpirationTimestampMs"] as? JsonPrimitive)?.longOrNull ?: (System.currentTimeMillis() + 3_000_000)
            return
        }
        if (!PATHFINDER.containsMatchIn(url)) return
        headers["client-token"]?.takeIf { it.isNotBlank() }?.let { clientToken = it }
        headers["spotify-app-version"]?.takeIf { it.isNotBlank() }?.let { appVersion = it }
        if ((c["status"] as? JsonPrimitive)?.longOrNull != 200L) return
        val method = (c["method"] as? JsonPrimitive)?.contentOrNull?.uppercase() ?: "GET"
        val body: JsonObject = if (method == "POST") {
            runCatching { json.parseToJsonElement((c["body"] as? JsonPrimitive)?.contentOrNull.orEmpty()) as JsonObject }.getOrNull() ?: return
        } else {
            val u = runCatching { url.toHttpUrl() }.getOrNull() ?: return
            buildJsonObject {
                put("operationName", u.queryParameter("operationName").orEmpty())
                runCatching { put("variables", json.parseToJsonElement(u.queryParameter("variables").orEmpty())) }
                runCatching { put("extensions", json.parseToJsonElement(u.queryParameter("extensions").orEmpty())) }
            }
        }
        val name = (body["operationName"] as? JsonPrimitive)?.contentOrNull ?: return
        // The home page's request has changed names over time: know it by what it returns (shelves of playlists).
        val op = when {
            name in ALL_OPS -> name
            text.contains("sectionItems") && runCatching { SpotifyPathfinder.homeSections(json.parseToJsonElement(text)).isNotEmpty() }.getOrDefault(false) -> SpotifyPathfinder.HOME
            else -> return
        }
        // Keep the request that returned the most shelves (the first answer can be a short preview).
        if (op == SpotifyPathfinder.HOME && name != op) {
            val count = runCatching { SpotifyPathfinder.homeSections(json.parseToJsonElement(text)).size }.getOrDefault(0)
            if (count < homeShelves) return
            homeShelves = count
        }
        val tpl = Template(url.substringBefore('?'), method, body)
        templates[op] = tpl
        prefs.edit().putString("tpl_$op", json.encodeToString(JsonObject.serializer(), templateJson(tpl))).apply()
    }

    private fun templateJson(t: Template) = buildJsonObject { put("url", t.url); put("method", t.method); put("body", t.body) }
    private fun templateFrom(o: JsonObject) = Template(
        (o["url"] as JsonPrimitive).content, (o["method"] as JsonPrimitive).content, o["body"] as JsonObject)

    private inner class Bridge {
        @JavascriptInterface fun capture(raw: String) = onCaptured(raw)
    }

    /**
     * Open Spotify's web player invisibly (as a desktop page) until it has fetched its token and the
     * requests in [wanted]; visit Liked Songs and a playlist if those requests haven't been seen yet.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun watchWebPlayer(wanted: Set<String>) {
        token = null
        anonymous = false
        var web: WebView? = null
        val firstLoad = CompletableDeferred<Unit>()
        try {
            withContext(Dispatchers.Main) {
                web = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = DESKTOP_UA
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    // A real size, so the page lays out its desktop library sidebar.
                    measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 1280, 900)
                    addJavascriptInterface(Bridge(), "GhosttunesSpotify")
                    val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                    if (early) WebViewCompat.addDocumentStartJavaScript(this, HOOK_JS, setOf("https://open.spotify.com"))
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                            if (!early) view.evaluateJavascript(HOOK_JS, null)
                        }
                        override fun onPageFinished(view: WebView, url: String?) { firstLoad.complete(Unit) }
                    }
                    loadUrl(OPEN_URL)
                }
            }
            firstLoad.await()
            suspend fun waitFor(check: () -> Boolean, ms: Long) { var waited = 0L; while (!check() && waited < ms) { delay(250); waited += 250 } }
            waitFor({ token != null && clientToken != null && (wanted - setOf(SpotifyPathfinder.LIKED, SpotifyPathfinder.PLAYLIST, SpotifyPathfinder.HOME)).all(templates::containsKey) }, 15_000)
            if (token == null || anonymous) return
            readHomePage(web)
            for ((op, path) in listOf(SpotifyPathfinder.LIKED to "collection/tracks", SpotifyPathfinder.PLAYLIST to "playlist/$SAMPLE_PLAYLIST")) {
                if (op !in wanted || templates.containsKey(op)) continue
                withContext(Dispatchers.Main) { web?.loadUrl(OPEN_URL + path) }
                waitFor({ templates.containsKey(op) }, 12_000)
            }
        } finally {
            withContext(Dispatchers.Main) { web?.apply { stopLoading(); destroy() } }
        }
    }

    /** Shelves read off the home page itself (titles and playlist cards), with when they were read. */
    @Volatile private var homeScrape: Pair<Long, List<Pair<String, List<SpotifyPlaylist>>>>? = null
    private val homeScript by lazy { context.assets.open("spotify-home-scrape.js").bufferedReader().use { it.readText() } }

    /** Read the home page's shelves once they've rendered (up to ~12 s; stops when they stop changing). */
    private suspend fun readHomePage(web: WebView?) {
        var best: List<Pair<String, List<SpotifyPlaylist>>> = emptyList()
        var lastCount = -1
        for (attempt in 1..12) {
            delay(1_000)
            val raw = withContext(Dispatchers.Main) {
                val done = CompletableDeferred<String?>()
                web?.evaluateJavascript(homeScript) { done.complete(it) } ?: done.complete(null)
                done
            }.await()
            val shelves = runCatching { parseScrape(raw) }.getOrDefault(emptyList())
            if (shelves.size > best.size) best = shelves
            if (shelves.isNotEmpty() && shelves.size == lastCount) break
            lastCount = shelves.size
        }
        if (best.isNotEmpty()) homeScrape = System.currentTimeMillis() to best
    }

    /** evaluateJavascript hands back the JSON text as a quoted string. */
    private fun parseScrape(raw: String?): List<Pair<String, List<SpotifyPlaylist>>> {
        val text = (json.parseToJsonElement(raw ?: return emptyList()) as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        return (json.parseToJsonElement(text) as JsonArray).mapNotNull { sec ->
            val o = sec as? JsonObject ?: return@mapNotNull null
            val title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { e ->
                val i = e as? JsonObject ?: return@mapNotNull null
                fun f(k: String) = (i[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
                f("id").takeIf { it.isNotBlank() }?.let { SpotifyPlaylist(it, f("title"), f("subtitle"), f("thumbnail")) }
            }
            if (items.isEmpty()) null else title to items
        }
    }

    private fun JsonObject.with(vararg pairs: Pair<String, JsonElement>) = JsonObject(this + pairs)

    /** Send the web player's [op] request with changed [variables]. */
    private suspend fun query(op: String, variables: (JsonObject) -> JsonObject, retried: Boolean = false): JsonElement {
        val t = ensure(op)
        val tpl = templates[op] ?: throw IOException("no_template")
        val vars = variables((tpl.body["variables"] as? JsonObject) ?: JsonObject(emptyMap()))
        val body = tpl.body.with("variables" to vars)
        val builder = if (tpl.method == "POST") {
            Request.Builder().url(tpl.url).post(json.encodeToString(JsonObject.serializer(), body).toRequestBody("application/json;charset=UTF-8".toMediaType()))
        } else {
            val u = tpl.url.toHttpUrl().newBuilder()
            body.forEach { (k, v) -> u.addQueryParameter(k, if (v is JsonPrimitive && v.isString) v.content else v.toString()) }
            Request.Builder().url(u.build())
        }
        builder.header("Authorization", "Bearer $t").header("App-Platform", "WebPlayer").header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com").header("Referer", OPEN_URL).header("User-Agent", DESKTOP_UA)
        clientToken?.let { builder.header("client-token", it) }
        appVersion?.let { builder.header("spotify-app-version", it) }
        val (code, text) = withContext(Dispatchers.IO) { http.newCall(builder.build()).execute().use { it.code to it.body?.string().orEmpty() } }
        if (code == 401 && !retried) { token = null; return query(op, variables, true) }
        if (code == 401) throw SpotifySignedOut()
        if (code == 429) throw IOException("Spotify is busy right now. Try again in a minute.")
        val result = runCatching { json.parseToJsonElement(text) }.getOrNull()
        val err = result?.let(SpotifyPathfinder::errors)
        if (code !in 200..299 || result == null || (err != null && (result as? JsonObject)?.get("data") == null)) {
            // Spotify updated its web player: forget this request so we learn the new one next time.
            if (code in 400..499 || err?.contains("PersistedQuery", ignoreCase = true) == true) {
                templates.remove(op)
                prefs.edit().remove("tpl_$op").apply()
            }
            throw IOException("Spotify didn't respond ($code)")
        }
        return result
    }

    /** Page through a list (playlist songs, Liked Songs, your library). */
    private suspend fun <T> pages(op: String, limit: Int, max: Int, extra: (JsonObject) -> JsonObject = { it }, read: (JsonElement) -> List<T>): List<T> {
        val out = mutableListOf<T>()
        var offset = 0
        var total: Long? = null
        while (offset < max && (total == null || offset < total)) {
            val page = query(op, { extra(it).with("offset" to JsonPrimitive(offset), "limit" to JsonPrimitive(limit)) })
            val items = read(page)
            if (total == null) total = SpotifyPathfinder.total(page)
            out += items
            if (items.isEmpty() && (total == null || offset == 0)) break
            offset += limit
        }
        return out.take(max)
    }

    // ---- Spotify Web API (used when the web player's way isn't available) ----

    private suspend fun api(path: String): JsonObject = withContext(Dispatchers.IO) {
        val t = ensure(null)
        val req = Request.Builder().url(if (path.startsWith("http")) path else "https://api.spotify.com/v1/$path").header("Authorization", "Bearer $t").build()
        http.newCall(req).execute().use { res ->
            if (res.code == 401) { token = null; throw SpotifySignedOut() }
            if (res.code == 429) throw IOException("Spotify is busy right now. Try again in a minute.")
            if (!res.isSuccessful) throw IOException("Spotify didn't respond (${res.code})")
            json.parseToJsonElement(res.body!!.string()) as JsonObject
        }
    }

    private suspend fun paged(first: String, max: Int): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        var next: String? = first
        while (next != null && out.size < max) {
            val page = api(next)
            out += (page["items"] as? JsonArray).orEmpty()
            next = (page["next"] as? JsonPrimitive)?.contentOrNull
        }
        return out.take(max)
    }

    /** Try the web player's way first, then the Web API; a sign-out is never retried. */
    private suspend fun <T> either(primary: suspend () -> T, fallback: suspend () -> T): T =
        try { primary() } catch (e: SpotifySignedOut) { throw e } catch (e: Exception) {
            try { fallback() } catch (f: SpotifySignedOut) { throw f } catch (f: Exception) { throw if (e.message == "no_template") f else e }
        }

    suspend fun me(): SpotifyAccountInfo = either(
        { query(SpotifyPathfinder.PROFILE, { it }).let(SpotifyPathfinder::profile) ?: throw IOException("no_template") },
        { api("me").let { o -> SpotifyAccountInfo((o["display_name"] as? JsonPrimitive)?.contentOrNull ?: "Spotify", image(o["images"])) } },
    )

    /** Your Spotify home shelves (radio, mixes, made for you); empty if Spotify doesn't show them. */
    suspend fun home(fresh: Boolean = false): List<Pair<String, List<SpotifyPlaylist>>> {
        if (fresh) homeScrape = null
        val fromPlayer = try { SpotifyPathfinder.homeSections(query(SpotifyPathfinder.HOME, { it })) } catch (e: SpotifySignedOut) { throw e } catch (e: Exception) { emptyList() }
        if (fromPlayer.isNotEmpty()) return fromPlayer
        // Otherwise the shelves as shown on the home page (read when the web player was last opened).
        homeScrape?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000 }?.let { return it.second }
        lock.withLock {
            if (!hasSession()) throw SpotifySignedOut()
            if (homeScrape == null) withTimeoutOrNull(45_000) { watchWebPlayer(ALL_OPS.filterNot { templates.containsKey(it) }.toSet()) }
        }
        return homeScrape?.second.orEmpty()
    }

    /** Liked Songs first, then your playlists. */
    suspend fun playlists(): List<SpotifyPlaylist> {
        val items = either(
            {
                pages(SpotifyPathfinder.LIBRARY, 50, 300, extra = { v -> if (v.containsKey("flatten")) v.with("flatten" to JsonPrimitive(true)) else v },
                    read = SpotifyPathfinder::playlists).distinctBy { it.id }
            },
            {
                paged("me/playlists?limit=50", 300).mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    val count = ((o["tracks"] as? JsonObject)?.get("total") as? JsonPrimitive)?.longOrNull
                    val owner = ((o["owner"] as? JsonObject)?.get("display_name") as? JsonPrimitive)?.contentOrNull
                    SpotifyPlaylist(id, (o["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                        listOfNotNull("Playlist", owner, count?.let { "$it songs" }).joinToString(" · "), image(o["images"]))
                }
            },
        )
        return listOf(SpotifyPlaylist(LIKED, "Liked Songs", "Your saved songs", "")) + items
    }

    /** Songs in a playlist (or Liked Songs) as import sources (title, artist, length). */
    suspend fun sources(id: String): List<PlaylistImporter.Source> = if (id == LIKED) either(
        { pages(SpotifyPathfinder.LIKED, 50, 1000, read = SpotifyPathfinder::tracks) },
        { paged("me/tracks?limit=50", 1000).mapNotNull { e -> spotifyTrackSource((e as? JsonObject)?.get("track")) } },
    ) else either(
        { pages(SpotifyPathfinder.PLAYLIST, 100, 1000, extra = { it.with("uri" to JsonPrimitive("spotify:playlist:$id")) }, read = SpotifyPathfinder::tracks) },
        { paged("playlists/$id/tracks?limit=100", 1000).mapNotNull { e -> spotifyTrackSource((e as? JsonObject)?.get("track")) } },
    )

    private fun image(e: JsonElement?): String =
        ((e as? JsonArray)?.firstOrNull() as? JsonObject)?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    companion object {
        const val OPEN_URL = "https://open.spotify.com/"
        const val LIKED = "liked"
        /** A public playlist the web player opens once so we can learn how it asks for a playlist. */
        private const val SAMPLE_PLAYLIST = "37i9dQZF1DXcBWIGoYBM5M"
        private val ALL_OPS = listOf(SpotifyPathfinder.PROFILE, SpotifyPathfinder.LIBRARY, SpotifyPathfinder.LIKED, SpotifyPathfinder.PLAYLIST, SpotifyPathfinder.HOME)
        private val PATHFINDER = Regex("""/pathfinder/v\d+/query""")
        /** Spotify's sign-in and web player as a desktop page (the phone version pushes the Spotify app). */
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** Runs in the hidden web player before its own scripts: reports its token and library requests to us. */
        private val HOOK_JS = """
            (function () {
              if (window.__ghosttunesHook || !window.GhosttunesSpotify) return;
              window.__ghosttunesHook = true;
              var want = /\/api\/token|\/pathfinder\/v\d+\/query/;
              function report(url, method, headers, body, status, text) {
                try { GhosttunesSpotify.capture(JSON.stringify({ url: url, method: method, headers: headers, body: body, status: status, text: text })); } catch (e) {}
              }
              var origFetch = window.fetch;
              window.fetch = function (input, init) {
                var url = typeof input === 'string' ? input : (input && input.url) || String(input);
                if (!want.test(url)) return origFetch.apply(this, arguments);
                var method = (init && init.method) || (input && input.method) || 'GET';
                var headers = {};
                try { new Headers((init && init.headers) || (input && input.headers) || {}).forEach(function (v, k) { headers[k] = v; }); } catch (e) {}
                var bodyP = Promise.resolve(init && typeof init.body === 'string' ? init.body : null);
                if (init == null && input && typeof input.clone === 'function') { try { bodyP = input.clone().text(); } catch (e) {} }
                return origFetch.apply(this, arguments).then(function (res) {
                  try {
                    Promise.all([bodyP, res.clone().text()]).then(function (r) { report(url, method, headers, r[0], res.status, r[1]); });
                  } catch (e) {}
                  return res;
                });
              };
              var open = XMLHttpRequest.prototype.open, send = XMLHttpRequest.prototype.send, setH = XMLHttpRequest.prototype.setRequestHeader;
              XMLHttpRequest.prototype.open = function (m, u) { this.__gt = { method: m, url: String(u), headers: {} }; return open.apply(this, arguments); };
              XMLHttpRequest.prototype.setRequestHeader = function (k, v) { if (this.__gt) this.__gt.headers[k] = v; return setH.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function (b) {
                var x = this, g = x.__gt;
                if (g && want.test(g.url)) x.addEventListener('load', function () { report(g.url, g.method, g.headers, typeof b === 'string' ? b : null, x.status, x.responseText); });
                return send.apply(this, arguments);
              };
            })();
        """.trimIndent()
    }
}

/** One Spotify track object -> what we need to find it on YouTube. Local files and episodes are skipped. */
internal fun spotifyTrackSource(track: JsonElement?): PlaylistImporter.Source? {
    val t = track as? JsonObject ?: return null
    if ((t["type"] as? JsonPrimitive)?.contentOrNull?.let { it != "track" } == true) return null
    if ((t["is_local"] as? JsonPrimitive)?.booleanOrNull == true) return null
    val title = (t["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    val artist = (t["artists"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }.joinToString(", ")
    val ms = (t["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0
    return PlaylistImporter.Source(title, artist, (ms / 1000).toInt())
}
