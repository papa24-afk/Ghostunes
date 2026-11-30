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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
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
import com.ghosttunes.mobile.data.direct.PlaylistImporter
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.data.spotify.SpotifyAccount
import com.ghosttunes.mobile.data.spotify.SpotifyAccountInfo
import com.ghosttunes.mobile.data.spotify.SpotifyPlaylist
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.LocalBottomPadding
import com.ghosttunes.mobile.ui.SpotifyLoginRoute
import com.ghosttunes.mobile.ui.SpotifyPlaylistRoute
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

data class SpotifyUi(
    val signedIn: Boolean = false,
    val account: SpotifyAccountInfo? = null,
    val playlists: List<SpotifyPlaylist>? = null,
    val tracks: List<Track>? = null,
    val progress: Pair<Int, Int>? = null,
    val unmatched: Int = 0,
    val error: String? = null,
)

@HiltViewModel
class SpotifyViewModel @Inject constructor(
    private val account: SpotifyAccount,
    private val importer: PlaylistImporter,
    private val library: com.ghosttunes.mobile.data.repo.LibraryRepository,
) : ViewModel() {
    private val _ui = MutableStateFlow(SpotifyUi(signedIn = account.signedIn.value))
    val ui: StateFlow<SpotifyUi> = _ui
    private var wantsLibrary = false

    init {
        viewModelScope.launch { account.signedIn.collect { if (it && wantsLibrary && _ui.value.playlists == null) loadLibrary() } }
    }

    private fun fail(e: Throwable) {
        _ui.value = _ui.value.copy(signedIn = account.signedIn.value, error = e.message ?: "Couldn't reach Spotify.", progress = null)
    }

    fun loadLibrary() = viewModelScope.launch {
        wantsLibrary = true
        if (!account.signedIn.value) { _ui.value = SpotifyUi(signedIn = false); return@launch }
        _ui.value = _ui.value.copy(signedIn = true, error = null)
        runCatching { account.me() }.onSuccess { _ui.value = _ui.value.copy(account = it) }
        runCatching { account.playlists() }.onSuccess { _ui.value = _ui.value.copy(playlists = it) }.onFailure(::fail)
    }

    /** Read the playlist from Spotify, then find each song to play (cached for this session). */
    fun loadPlaylist(id: String, title: String) = viewModelScope.launch {
        cache[id]?.let { _ui.value = _ui.value.copy(tracks = it.first, unmatched = it.second, progress = null, error = null); return@launch }
        _ui.value = _ui.value.copy(tracks = null, progress = 0 to 0, error = null)
        runCatching {
            // Signed in: your version via your account. Otherwise (or if that fails) public playlists
            // still load from their public Spotify page, no sign-in needed.
            val resolved = runCatching { PlaylistImporter.Resolved(PlaylistImporter.Platform.Spotify, title, "Spotify", account.sources(id)) }
                .getOrElse { e -> if (id == SpotifyAccount.LIKED) throw e else importer.resolve("https://open.spotify.com/playlist/$id") }
            importer.match(resolved) { done, total ->
                _ui.value = _ui.value.copy(progress = done to total)
            }
        }.onSuccess { r ->
            cache[id] = r.tracks to r.unmatched.size
            _ui.value = _ui.value.copy(tracks = r.tracks, unmatched = r.unmatched.size, progress = null)
        }.onFailure(::fail)
    }

    fun signedIn() = account.onSignedIn()

    /** Keep a copy in your Ghosttunes library (stays after you sign out). */
    fun save(title: String, onDone: () -> Unit) = viewModelScope.launch {
        val tracks = _ui.value.tracks.orEmpty()
        if (tracks.isEmpty()) return@launch
        library.importPlaylist(title, tracks, tracks.firstOrNull()?.thumbnail)
        onDone()
    }
    fun signOut() { account.signOut(); _ui.value = SpotifyUi(signedIn = false) }

    private companion object { val cache = HashMap<String, Pair<List<Track>, Int>>() }
}

/** Library → Spotify: sign in, or your account and playlists. */
@Composable
fun SpotifyLibraryScreen(embedded: Boolean = false, vm: SpotifyViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val actions = LocalActions.current
    val bottom = LocalBottomPadding.current
    LaunchedEffect(Unit) { vm.loadLibrary() }

    Column(Modifier.fillMaxSize()) {
        // Signing out lives in Profile (one place for accounts).
        if (!embedded) Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("Spotify", style = TypeScale.title, color = GT.Text, modifier = Modifier.weight(1f))
        }
        if (!ui.signedIn) {
            Column(Modifier.fillMaxSize().padding(Space.edge), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Bring your Spotify library", style = TypeScale.title, color = GT.Text)
                Spacer(Modifier.height(Space.xs))
                Text("Sign in on Spotify's own page to see your playlists and Liked Songs here. Songs play through Ghosttunes; your sign-in stays on this phone.",
                    style = TypeScale.body, color = GT.TextSecondary)
                ui.error?.let { Spacer(Modifier.height(Space.xs)); Text(it, style = TypeScale.body, color = GT.Accent) }
                Spacer(Modifier.height(Space.lg))
                PillButton("Sign in", { actions.nav.navigate(SpotifyLoginRoute) }, filled = true)
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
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
                    Modifier.fillMaxWidth().heightIn(min = Space.row).clickable { actions.nav.navigate(SpotifyPlaylistRoute(p.id, p.title)) }.padding(horizontal = Space.edge, vertical = Space.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (p.id == SpotifyAccount.LIKED || p.thumbnail.isBlank()) {
                        Box(Modifier.size(Space.rowArt).clip(RoundedCornerShape(Radii.rowArt)).background(GT.Surface3), contentAlignment = Alignment.Center) {
                            Icon(if (p.id == SpotifyAccount.LIKED) Icons.Rounded.Favorite else Icons.AutoMirrored.Rounded.QueueMusic, null, tint = GT.Accent)
                        }
                    } else {
                        Artwork(p.thumbnail, null, Modifier.size(Space.rowArt), RoundedCornerShape(Radii.rowArt))
                    }
                    Spacer(Modifier.width(Space.sm))
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = TypeScale.bodyLarge, color = GT.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.subtitle, style = TypeScale.body, color = GT.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** A Spotify playlist, songs found and played through Ghosttunes. */
@Composable
fun SpotifyPlaylistScreen(id: String, title: String, vm: SpotifyViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    LaunchedEffect(id) { vm.loadPlaylist(id, title) }
    val tracks = ui.tracks.orEmpty()
    val meta = when {
        ui.progress != null -> ui.progress!!.let { (d, t) -> if (t == 0) "Reading from Spotify…" else "Finding songs $d of $t…" }
        ui.unmatched > 0 -> "${tracks.size} songs · ${ui.unmatched} not found"
        else -> "${tracks.size} songs"
    }
    val actions = LocalActions.current
    CollectionScaffold(
        CollectionHeader(title, "Spotify", meta, art = tracks.firstOrNull()?.thumbnail?.takeIf { id != SpotifyAccount.LIKED },
            glyph = if (id == SpotifyAccount.LIKED) ({ GlyphTile(Icons.Rounded.Favorite) }) else null),
        tracks, loading = ui.tracks == null && ui.error == null, error = ui.error, onRetry = { vm.loadPlaylist(id, title) }, from = title,
        emptyTitle = "This playlist is empty",
        onSave = { vm.save(title) { actions.snack("Saved to Your Library") } },
    )
}

// Spotify's sign-in can hand off to Google, Apple or Facebook; anything else is blocked.
private val SPOTIFY_ALLOWED = listOf(
    Regex("""(^|\.)spotify\.com$"""), Regex("""(^|\.)scdn\.co$"""), Regex("""(^|\.)spotifycdn\.com$"""),
    Regex("""(^|\.)google\.[a-z.]+$"""), Regex("""(^|\.)gstatic\.com$"""), Regex("""(^|\.)googleusercontent\.com$"""),
    Regex("""(^|\.)apple\.com$"""), Regex("""(^|\.)facebook\.com$"""), Regex("""(^|\.)fbcdn\.net$"""),
)
private fun spotifyAllowed(url: String) = runCatching { URI(url) }.getOrNull()?.let { u -> u.scheme == "https" && SPOTIFY_ALLOWED.any { it.containsMatchIn(u.host.orEmpty()) } } ?: false

// Like Echo: the plain email + password form (no app hand-off), shown as a desktop page.
private const val SPOTIFY_SIGN_IN_URL = "https://accounts.spotify.com/en/login?allow_password=1"

/** Spotify's own sign-in page. Once its session cookie appears, we're signed in. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SpotifyLoginScreen(vm: SpotifyViewModel = hiltViewModel()) {
    val actions = LocalActions.current
    var done by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var desktop by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            // Back goes back a page inside the sign-in first; only then leaves it.
            val goBack: () -> Unit = { if (web?.canGoBack() == true) web?.goBack() else actions.nav.popBackStack() }
            androidx.activity.compose.BackHandler(onBack = goBack)
            IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("Sign in to Spotify", style = TypeScale.title, color = GT.Text, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = { web?.reload() }) { Icon(Icons.Rounded.Refresh, "Reload", tint = GT.TextSecondary) }
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.Rounded.Close, "Close sign-in", tint = GT.TextSecondary) }
        }
        Text("Spotify may suspend accounts used with unofficial apps. Consider a second account.",
            style = TypeScale.body, color = GT.TextSecondary, modifier = Modifier.padding(horizontal = Space.edge, vertical = Space.xxs))
        (blocked ?: pageError)?.let { msg ->
            Row(Modifier.padding(horizontal = Space.edge, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(msg, style = TypeScale.body, color = GT.Accent, modifier = Modifier.weight(1f))
                PillButton("Reload", { blocked = null; pageError = null; web?.loadUrl(SPOTIFY_SIGN_IN_URL) })
            }
        }
        Text(
            if (desktop) "Use phone page" else "Trouble signing in? Use desktop page",
            style = TypeScale.label, color = GT.TextSecondary,
            modifier = Modifier.padding(horizontal = Space.edge, vertical = Space.xxs).clip(CircleShape).clickable {
                desktop = !desktop
                web?.apply {
                    settings.userAgentString = if (desktop) SpotifyAccount.DESKTOP_UA else android.webkit.WebSettings.getDefaultUserAgent(context)
                    settings.loadWithOverviewMode = desktop
                    settings.useWideViewPort = desktop
                    loadUrl(SPOTIFY_SIGN_IN_URL)
                }
            }.padding(vertical = Space.xxs),
        )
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
                    // The phone browser's real identity: pretending to be desktop Chrome makes Spotify's bot
                    // check fail ("Oops! Something went wrong"). "Use desktop page" switches if needed.
                    if (desktop) {
                        settings.userAgentString = SpotifyAccount.DESKTOP_UA
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                    }
                    layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    webChromeClient = android.webkit.WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        // A school/work firewall replaced Spotify's certificate: never continue, explain instead.
                        override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                            handler.cancel()
                            blocked = "This network is blocking Spotify's secure sign-in (common on school or work Wi-Fi). Try mobile data."
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            request.isForMainFrame && !spotifyAllowed(request.url.toString())

                        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) { loading = true; pageError = null }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                            if (request.isForMainFrame) { loading = false; pageError = "Couldn't load Spotify's sign-in page (${error.description})." }
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            loading = false
                            if (done) return
                            val cookie = CookieManager.getInstance().getCookie(SpotifyAccount.OPEN_URL).orEmpty()
                            if (!cookie.contains("sp_dc=")) return
                            done = true
                            CookieManager.getInstance().flush()
                            vm.signedIn()
                            view.stopLoading()
                            actions.nav.popBackStack()
                        }
                    }
                    web = this
                    loadUrl(SPOTIFY_SIGN_IN_URL)
                }
            },
            onRelease = { it.stopLoading(); it.destroy() },
        )
    }
}
