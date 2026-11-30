package com.ghosttunes.mobile.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghosttunes.mobile.data.net.ArtworkUrls
import com.ghosttunes.mobile.data.spotify.SpotifyAccount
import com.ghosttunes.mobile.data.spotify.SpotifyPlaylist
import com.ghosttunes.mobile.data.ytm.YtmClient
import com.ghosttunes.mobile.data.ytm.YtmHomeSection
import com.ghosttunes.mobile.data.ytm.YtmSessionStore
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.SpotifyPlaylistRoute
import com.ghosttunes.mobile.ui.YtmPlaylistRoute
import com.ghosttunes.mobile.ui.components.ArtCard
import com.ghosttunes.mobile.ui.components.SectionHeader
import com.ghosttunes.mobile.ui.theme.Space
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import javax.inject.Inject

data class AccountHomeUi(
    val ytm: List<YtmHomeSection> = emptyList(),
    val spotifyHome: List<Pair<String, List<SpotifyPlaylist>>> = emptyList(),
    val spotify: List<SpotifyPlaylist> = emptyList(),
)

/** Your YouTube Music home and Spotify playlists, for the Home screen (only when signed in). */
@HiltViewModel
class AccountHomeViewModel @Inject constructor(
    private val ytmStore: YtmSessionStore,
    private val ytm: YtmClient,
    private val spotify: SpotifyAccount,
) : ViewModel() {
    private val _ui = MutableStateFlow(AccountHomeUi())
    val ui: StateFlow<AccountHomeUi> = _ui
    private var loadedKey = -1

    /** Load your account rows; [refreshKey] going up (pull to refresh) fetches them fresh. */
    fun load(refreshKey: Int) {
        if (loadedKey == refreshKey) return
        val fresh = loadedKey >= 0
        loadedKey = refreshKey
        viewModelScope.launch {
            // On refresh, each row's items come in a new order (YouTube sends the same order back).
            if (ytmStore.session.value != null) runCatching { ytm.home() }.onSuccess { secs ->
                if (!fresh) { _ui.value = _ui.value.copy(ytm = secs); return@onSuccess }
                // Refresh: each row shows a new set: 12 picked at random from its full list (its "More"
                // page) when it has one, else from what it holds; never the same handful in the same order.
                val shown = _ui.value.ytm.associate { it.title to it.items.map { i -> i.id }.toSet() }
                val rows = secs.map { sec ->
                    async {
                        val pool = (runCatching { ytm.more(sec) }.getOrDefault(emptyList()) + sec.items).distinctBy { "${it.kind}:${it.id}" }
                        val before = shown[sec.title].orEmpty()
                        val fresher = pool.filter { it.id !in before }.shuffled()
                        sec.copy(items = (fresher + pool.filter { it.id in before }.shuffled()).take(12))
                    }
                }.awaitAll()
                _ui.value = _ui.value.copy(ytm = rows)
            }
        }
        viewModelScope.launch {
            if (spotify.signedIn.value) {
                runCatching { spotify.home(fresh) }
                    .onSuccess { rows -> _ui.value = _ui.value.copy(spotifyHome = if (fresh) rows.map { (t, l) -> t to l.shuffled() } else rows) }
                runCatching { spotify.playlists() }.onSuccess { _ui.value = _ui.value.copy(spotify = it) }
            }
        }
    }
}

@Composable
fun AccountHome(refreshKey: Int = 0, vm: AccountHomeViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val actions = LocalActions.current
    LaunchedEffect(refreshKey) { vm.load(refreshKey) }
    Column {
        // YouTube Music and Spotify shelves take turns.
        for (i in 0 until maxOf(ui.ytm.size, ui.spotifyHome.size)) {
            ui.ytm.getOrNull(i)?.let { section ->
                SectionHeader(section.title, action = "YouTube Music", onAction = {})
                LazyRow(contentPadding = PaddingValues(horizontal = Space.edge), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    items(section.items, key = { "${it.kind}-${it.id}" }) { item ->
                        ArtCard(
                            item.title, item.subtitle, ArtworkUrls.sized(item.thumbnail, ArtworkUrls.Size.Card),
                            onClick = {
                                when (item.kind) {
                                    "song" -> {
                                        val songs = section.items.mapNotNull { it.track }
                                        val i = songs.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                                        actions.play(songs.ifEmpty { listOfNotNull(item.track) }, i, section.title)
                                    }
                                    "artist" -> actions.openArtist(item.id, item.title)
                                    else -> actions.nav.navigate(YtmPlaylistRoute(item.id, item.title))
                                }
                            },
                            size = 148.dp,
                            circle = item.kind == "artist",
                        )
                    }
                }
            }
            ui.spotifyHome.getOrNull(i)?.let { (title, lists) -> SpotifyRow(title, lists) }
        }
        if (ui.spotify.isNotEmpty()) SpotifyRow("Your Spotify", ui.spotify)
    }
}

@Composable
private fun SpotifyRow(title: String, lists: List<SpotifyPlaylist>) {
    val actions = LocalActions.current
    SectionHeader(title, action = "Spotify", onAction = {})
    LazyRow(contentPadding = PaddingValues(horizontal = Space.edge), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        items(lists, key = { it.id }) { p ->
            ArtCard(p.title, p.subtitle, p.thumbnail.ifBlank { null }, onClick = { actions.nav.navigate(SpotifyPlaylistRoute(p.id, p.title)) }, size = 148.dp)
        }
    }
}
