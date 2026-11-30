package com.ghosttunes.mobile.ui.library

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghosttunes.mobile.data.spotify.SpotifyAccount
import com.ghosttunes.mobile.data.ytm.YtmClient
import com.ghosttunes.mobile.data.ytm.YtmSessionStore
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.ProfileRoute
import com.ghosttunes.mobile.ui.SettingsRoute
import com.ghosttunes.mobile.ui.SpotifyLoginRoute
import com.ghosttunes.mobile.ui.YtmLoginRoute
import com.ghosttunes.mobile.ui.components.PillButton
import com.ghosttunes.mobile.ui.components.Artwork
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.Space
import com.ghosttunes.mobile.ui.theme.TypeScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ProfileUi(
    val ytmSignedIn: Boolean = false,
    val spotifySignedIn: Boolean = false,
    val ytmName: String? = null,
    val ytmPhoto: String? = null,
    val spotifyName: String? = null,
    val spotifyPhoto: String? = null,
)

/** Who's signed in where (for the profile picture at the top and the Profile screen). */
@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val ytmStore: YtmSessionStore,
    private val ytm: YtmClient,
    private val spotify: SpotifyAccount,
) : ViewModel() {
    private val _ui = MutableStateFlow(ProfileUi())
    val ui: StateFlow<ProfileUi> = _ui

    init {
        // Coming back from a sign-in page (or signing out anywhere) updates the cards straight away.
        viewModelScope.launch { ytmStore.session.collect { refresh() } }
        viewModelScope.launch { spotify.signedIn.collect { refresh() } }
    }

    fun signOutYtm() { ytmStore.clear(); refresh() }
    fun signOutSpotify() { spotify.signOut(); refresh() }

    fun refresh() = viewModelScope.launch {
        val y = ytmStore.session.value != null
        val s = spotify.signedIn.value
        _ui.value = _ui.value.copy(ytmSignedIn = y, spotifySignedIn = s)
        if (y && _ui.value.ytmPhoto == null) runCatching { ytm.account() }.onSuccess { _ui.value = _ui.value.copy(ytmName = it.name, ytmPhoto = it.photo) }
        if (s && _ui.value.spotifyPhoto == null) runCatching { spotify.me() }.onSuccess { _ui.value = _ui.value.copy(spotifyName = it.name, spotifyPhoto = it.photo) }
        if (!y) _ui.value = _ui.value.copy(ytmName = null, ytmPhoto = null)
        if (!s) _ui.value = _ui.value.copy(spotifyName = null, spotifyPhoto = null)
    }
}

/** Round profile picture for the top of Home and Library; opens Profile. */
@Composable
fun ProfileButton(size: Dp = 32.dp, vm: ProfileViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val actions = LocalActions.current
    LaunchedEffect(Unit) { vm.refresh() }
    val photo = ui.ytmPhoto?.takeIf { it.isNotBlank() } ?: ui.spotifyPhoto?.takeIf { it.isNotBlank() }
    IconButton(onClick = { actions.nav.navigate(ProfileRoute) }) {
        if (photo != null) {
            Artwork(photo, "Profile", Modifier.size(size), CircleShape)
        } else {
            Box(Modifier.size(size).clip(CircleShape).background(GT.Surface3), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Person, "Profile", tint = GT.Text, modifier = Modifier.size(size * 0.65f))
            }
        }
    }
}

/**
 * Profile: your accounts, one card each (YouTube Music, Spotify): who's signed in, and sign in or out.
 * Your playlists from them live in Library; Settings is one tap away.
 */
@Composable
fun ProfileScreen(vm: ProfileViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val actions = LocalActions.current
    LaunchedEffect(Unit) { vm.refresh() }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) } // "ytm" | "spotify"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = GT.Text) }
            Text("Profile", style = TypeScale.title, color = GT.Text, modifier = Modifier.weight(1f))
            IconButton(onClick = { actions.nav.navigate(SettingsRoute) }) { Icon(Icons.Rounded.Settings, "Settings", tint = GT.Text) }
        }
        // Your listening stats, Spotify-style.
        StatsCard(onOpen = { actions.nav.navigate(com.ghosttunes.mobile.ui.StatsRoute) })
        Spacer(Modifier.height(Space.md))
        Text("Accounts", style = TypeScale.label, color = GT.TextSecondary, modifier = Modifier.padding(horizontal = Space.edge, vertical = Space.xs))
        AccountCard(
            service = "YouTube Music", signedIn = ui.ytmSignedIn, name = ui.ytmName, photo = ui.ytmPhoto,
            onSignIn = { actions.nav.navigate(YtmLoginRoute) }, onSignOut = { confirm = "ytm" },
        )
        Spacer(Modifier.height(Space.sm))
        AccountCard(
            service = "Spotify", signedIn = ui.spotifySignedIn, name = ui.spotifyName, photo = ui.spotifyPhoto,
            onSignIn = { actions.nav.navigate(SpotifyLoginRoute) }, onSignOut = { confirm = "spotify" },
        )
        if (ui.ytmSignedIn || ui.spotifySignedIn) {
            Text(
                "Your playlists from these accounts are in Library.",
                style = TypeScale.body, color = GT.TextSecondary,
                modifier = Modifier.padding(horizontal = Space.edge, vertical = Space.md),
            )
        }
    }

    confirm?.let { which ->
        val service = if (which == "ytm") "YouTube Music" else "Spotify"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Sign out of $service?") },
            text = { Text("Its playlists leave your Library. Playlists you saved to your Ghosttunes library stay.") },
            confirmButton = {
                TextButton(onClick = { if (which == "ytm") vm.signOutYtm() else vm.signOutSpotify(); confirm = null }) { Text("Sign out", color = GT.Accent) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** One account: photo, name and service; Sign in, or Sign out. */
@Composable
private fun AccountCard(service: String, signedIn: Boolean, name: String?, photo: String?, onSignIn: () -> Unit, onSignOut: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = Space.edge)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(GT.Surface2)
            .padding(Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (signedIn && !photo.isNullOrBlank()) Artwork(photo, null, Modifier.size(48.dp), CircleShape)
        else Box(Modifier.size(48.dp).clip(CircleShape).background(GT.Surface3), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Person, null, tint = GT.Text) }
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Text(service, style = TypeScale.label, color = GT.TextSecondary)
            Text(
                if (signedIn) name ?: "Signed in" else "Not signed in",
                style = TypeScale.body.copy(fontWeight = FontWeight.SemiBold), color = GT.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(Space.sm))
        if (signedIn) PillButton("Sign out", onSignOut) else PillButton("Sign in", onSignIn, filled = true)
    }
}
