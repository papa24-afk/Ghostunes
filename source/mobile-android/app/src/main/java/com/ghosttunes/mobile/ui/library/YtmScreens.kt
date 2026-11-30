package com.ghosttunes.mobile.ui.library

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.data.ytm.YtmAccountInfo
import com.ghosttunes.mobile.data.ytm.YtmClient
import com.ghosttunes.mobile.data.ytm.YtmPlaylist
import com.ghosttunes.mobile.data.ytm.YtmSession
import com.ghosttunes.mobile.data.ytm.YtmSessionExpired
import com.ghosttunes.mobile.data.ytm.YtmSessionStore
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.LocalBottomPadding
import com.ghosttunes.mobile.ui.YtmLoginRoute
import com.ghosttunes.mobile.ui.YtmPlaylistRoute
import com.ghosttunes.mobile.ui.collection.CollectionHeader
import com.ghosttunes.mobile.ui.collection.CollectionScaffold
import com.ghosttunes.mobile.ui.collection.GlyphTile
import com.ghosttunes.mobile.ui.components.Artwork
import com.ghosttunes.mobile.ui.components.PillButton
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.Radii
import com.ghosttunes.mobile.ui.theme.Space
import com.ghosttunes.mobile.ui.theme.TypeScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.URI
import javax.inject.Inject

data class YtmUi(
    val signedIn: Boolean = false,
    val account: YtmAccountInfo? = null,
    val playlists: List<YtmPlaylist>? = null,
    val tracks: List<Track>? = null,
    val error: String? = null,
)

@HiltViewModel
class YtmViewModel @Inject constructor(
    private val store: YtmSessionStore,
    private val client: YtmClient,
    private val music: com.ghosttunes.mobile.data.repo.MusicRepository,
    private val library: com.ghosttunes.mobile.data.repo.LibraryRepository,
) : ViewModel() {
    private val _ui = MutableStateFlow(YtmUi(signedIn = store.session.value != null))
    val ui: StateFlow<YtmUi> = _ui
    private var wantsLibrary = false

    init {
        // Coming back from the sign-in page: load your library straight away.
        viewModelScope.launch { store.session.collect { if (it != null && wantsLibrary && _ui.value.playlists == null) loadLibrary() } }
    }

    private fun fail(e: Throwable) {
        if (e is YtmSessionExpired) store.clear()
        _ui.value = _ui.value.copy(signedIn = store.session.value != null, error = e.message ?: "Couldn't reach YouTube Music.")
    }

    fun loadLibrary() = viewModelScope.launch {
        wantsLibrary = true
        if (store.session.value == null) { _ui.value = YtmUi(signedIn = false); return@launch }
        _ui.value = _ui.value.copy(signedIn = true, error = null)
        runCatching { client.account() }.onSuccess { _ui.value = _ui.value.copy(account = it) }
        runCatching { client.playlists() }.onSuccess { _ui.value = _ui.value.copy(playlists = it) }.onFailure(::fail)
    }

    fun loadPlaylist(id: String) = viewModelScope.launch {
        _ui.value = _ui.value.copy(tracks = null, error = null)
        // Signed in: your version (private playlists, Liked Music). Otherwise, or if YouTube refuses this
        // one signed in, the public way (public playlists, mixes and albums need no sign-in).
        val signed = if (store.session.value != null) runCatching { client.playlist(id) } else Result.failure(YtmSessionExpired())
        signed.onSuccess { if (it.isNotEmpty() || id == "LM") { _ui.value = _ui.value.copy(tracks = it); return@launch } }
        if (id == "LM") { signed.exceptionOrNull()?.let(::fail); return@launch }
        val public = if (id.startsWith("MPRE")) music.album(id).map { it.tracks } else music.playlist(id).map { it.tracks }
        public.onSuccess { _ui.value = _ui.value.copy(tracks = it) }
            .onFailure { e -> fail(signed.exceptionOrNull()?.takeIf { it is YtmSessionExpired && store.session.value != null } ?: e) }
    }

    /** Keep a copy in your Ghosttunes library (stays after you sign out). */
    fun save(title: String, onDone: () -> Unit) = viewModelScope.launch {
        val tracks = _ui.value.tracks.orEmpty()
        if (tracks.isEmpty()) return@launch
        library.importPlaylist(title, tracks, tracks.firstOrNull()?.thumbnail)
        onDone()
    }

    fun saveSession(s: YtmSession) = store.save(s)
    fun signOut() { store.clear(); _ui.value = YtmUi(signedIn = false) }
}

/** Library → YouTube Music: sign in, or your account and playlists. */
@Composable
fun YtmLibraryScreen(embedded: Boolean = false, vm: YtmViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val actions = LocalActions.current
    val bottom = LocalBottomPadding.current
    LaunchedEffect(Unit) { vm.loadLibrary() }

    Column(Modifier.fillMaxSize()) {
        // Signing out lives in Profile (one place for accounts).
        if (!embedded) Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("YouTube Music", style = TypeScale.title, color = GT.Text, modifier = Modifier.weight(1f))
        }
        if (!ui.signedIn) {
            Column(Modifier.fillMaxSize().padding(Space.edge), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Bring your YouTube Music library", style = TypeScale.title, color = GT.Text)
                Spacer(Modifier.height(Space.xs))
                Text("Sign in with your Google account to see your playlists and liked songs here. You sign in on Google's own page; your sign-in stays on this phone.",
                    style = TypeScale.body, color = GT.TextSecondary)
                ui.error?.let { Spacer(Modifier.height(Space.xs)); Text(it, style = TypeScale.body, color = GT.Accent) }
                Spacer(Modifier.height(Space.lg))
                PillButton("Sign in", { actions.nav.navigate(YtmLoginRoute) }, filled = true)
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottom)) {
            item {
                Row(Modifier.padding(horizontal = Space.edge, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(ui.account?.photo, null, Modifier.size(36.dp), CircleShape)
                    Spacer(Modifier.width(Space.sm))
                    Text("Signed in as ${ui.account?.name ?: "your account"}", style = TypeScale.body, color = GT.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            ui.error?.let { e -> item { Text(e, style = TypeScale.body, color = GT.Accent, modifier = Modifier.padding(horizontal = Space.edge)) } }
            if (ui.playlists == null && ui.error == null) item {
                Box(Modifier.fillMaxWidth().padding(Space.lg), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = GT.Accent) }
            }
            items(ui.playlists.orEmpty(), key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Space.row).clickable { actions.nav.navigate(YtmPlaylistRoute(p.id, p.title)) }.padding(horizontal = Space.edge, vertical = Space.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (p.id == "LM" || p.thumbnail.isBlank()) {
                        Box(Modifier.size(Space.rowArt).clip(RoundedCornerShape(Radii.rowArt)).background(GT.Surface3), contentAlignment = Alignment.Center) {
                            Icon(if (p.id == "LM") Icons.Rounded.Favorite else Icons.AutoMirrored.Rounded.QueueMusic, null, tint = GT.Accent)
                        }
                    } else {
                        Artwork(p.thumbnail, null, Modifier.size(Space.rowArt), RoundedCornerShape(Radii.rowArt))
                    }
                    Spacer(Modifier.width(Space.sm))
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = TypeScale.bodyLarge, color = GT.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.subtitle.ifBlank { "Playlist" }, style = TypeScale.body, color = GT.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** One of your YouTube Music playlists, played like any other list. */
@Composable
fun YtmPlaylistScreen(id: String, title: String, vm: YtmViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    LaunchedEffect(id) { vm.loadPlaylist(id) }
    val tracks = ui.tracks.orEmpty()
    val actions = LocalActions.current
    CollectionScaffold(
        CollectionHeader(title, "YouTube Music", "${tracks.size} songs", art = tracks.firstOrNull()?.thumbnail?.takeIf { id != "LM" },
            glyph = if (id == "LM") ({ GlyphTile(Icons.Rounded.Favorite) }) else null),
        tracks, loading = ui.tracks == null && ui.error == null, error = ui.error, onRetry = { vm.loadPlaylist(id) }, from = title,
        emptyTitle = "This playlist is empty",
        onSave = { vm.save(title) { actions.snack("Saved to Your Library") } },
    )
}

private val ALLOWED = listOf(Regex("""(^|\.)google\.[a-z.]+$"""), Regex("""(^|\.)youtube\.com$"""), Regex("""(^|\.)gstatic\.com$"""), Regex("""(^|\.)googleusercontent\.com$"""))
private fun allowedUrl(url: String) = runCatching { URI(url) }.getOrNull()?.let { u -> u.scheme == "https" && ALLOWED.any { it.containsMatchIn(u.host.orEmpty()) } } ?: false

private const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"

/** Google's own sign-in page. When it lands on YouTube Music signed in, keep the session and go back. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtmLoginScreen(vm: YtmViewModel = hiltViewModel()) {
    val actions = LocalActions.current
    var done by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            // Back goes back a page inside the sign-in first; only then leaves it.
            val goBack: () -> Unit = { if (web?.canGoBack() == true) web?.goBack() else actions.nav.popBackStack() }
            androidx.activity.compose.BackHandler(onBack = goBack)
            IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("Sign in to YouTube Music", style = TypeScale.title, color = GT.Text, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = { web?.reload() }) { Icon(Icons.Rounded.Refresh, "Reload", tint = GT.TextSecondary) }
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.Rounded.Close, "Close sign-in", tint = GT.TextSecondary) }
        }
        (blocked ?: pageError)?.let { msg ->
            Row(Modifier.padding(horizontal = Space.edge, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(msg, style = TypeScale.body, color = GT.Accent, modifier = Modifier.weight(1f))
                PillButton("Reload", { blocked = null; pageError = null; web?.loadUrl(SIGN_IN_URL) })
            }
        }
        if (loading && blocked == null && pageError == null) {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(), color = GT.Accent)
        }
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(bottom = LocalBottomPadding.current), // stop above the mini-player + nav bar
            factory = { ctx ->
                WebView(ctx).apply {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    // The browser's own identity (pretending to be another browser makes Google refuse).
                    layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    webChromeClient = android.webkit.WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        // A school/work firewall replaced Google's certificate: never continue, explain instead.
                        override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                            handler.cancel()
                            blocked = "This network is blocking YouTube Music's secure sign-in (common on school or work Wi-Fi). Try mobile data."
                        }

                        // Only Google sign-in and YouTube pages.
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            request.isForMainFrame && !allowedUrl(request.url.toString())

                        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) { loading = true; pageError = null }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                            if (request.isForMainFrame) { loading = false; pageError = "Couldn't load Google's sign-in page (${error.description})." }
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            loading = false
                            if (done || runCatching { URI(url).host }.getOrNull() != "music.youtube.com") return
                            val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com").orEmpty()
                            if (YtmClient.sapisid(cookie) == null) return
                            view.evaluateJavascript(
                                "(function(){var c=window.ytcfg;return JSON.stringify({v:c&&c.get('VISITOR_DATA'),d:c&&c.get('DATASYNC_ID'),s:c&&c.get('SESSION_INDEX')});})()",
                            ) { raw ->
                                if (done) return@evaluateJavascript
                                // evaluateJavascript returns a JSON string literal; unwrap it, then read the fields.
                                val ids = runCatching {
                                    val inner = kotlinx.serialization.json.Json.parseToJsonElement(raw).let { (it as kotlinx.serialization.json.JsonPrimitive).content }
                                    kotlinx.serialization.json.Json.parseToJsonElement(inner) as kotlinx.serialization.json.JsonObject
                                }.getOrNull()
                                fun field(k: String) = (ids?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeUnless { it == "null" }.orEmpty()
                                if (field("v").isBlank()) return@evaluateJavascript
                                done = true
                                vm.saveSession(YtmSession(cookie, field("v"), field("d"), field("s").ifBlank { "0" }))
                                view.stopLoading()
                                view.clearCache(true)
                                actions.nav.popBackStack()
                            }
                        }
                    }
                    web = this
                    loadUrl(SIGN_IN_URL)
                }
            },
            onRelease = { it.stopLoading(); it.destroy() },
        )
    }
}
