package com.ghosttunes.mobile.ui.collection

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.data.net.ArtworkUrls
import com.ghosttunes.mobile.data.repo.LibraryRepository
import com.ghosttunes.mobile.data.repo.MusicRepository
import com.ghosttunes.mobile.download.DownloadRepository
import com.ghosttunes.mobile.ui.LocalActions
import com.ghosttunes.mobile.ui.common.MenuItem
import com.ghosttunes.mobile.ui.common.NameDialog
import com.ghosttunes.mobile.ui.components.trackArtModel
import com.ghosttunes.mobile.ui.player.GtSheet
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.Radii
import com.ghosttunes.mobile.ui.theme.Space
import com.ghosttunes.mobile.ui.theme.TypeScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Close

data class RemoteCollection(
    val header: CollectionHeader? = null,
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val artistId: String? = null,
    val artistName: String? = null,
)

@HiltViewModel
class CollectionViewModel @Inject constructor(
    private val music: MusicRepository,
    val library: LibraryRepository,
    val downloads: DownloadRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(RemoteCollection())
    val state: StateFlow<RemoteCollection> = _state
    private var lastLoad: (() -> Unit)? = null

    fun retry() = lastLoad?.invoke()

    fun album(id: String) {
        lastLoad = { album(id) }
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            music.album(id).onSuccess { a ->
                val meta = listOf(if (a.trackCount == 1) "Single" else "Album", a.year, a.durationText.substringAfter("• ").ifBlank { null })
                    .filterNotNull().filter { it.isNotBlank() }.joinToString(" · ")
                _state.value = RemoteCollection(
                    header = CollectionHeader(a.title, a.artist, meta, ArtworkUrls.sized(a.thumbnail, ArtworkUrls.Size.Hero)),
                    tracks = a.tracks, loading = false, artistName = a.artist,
                )
            }.onFailure { _state.value = RemoteCollection(loading = false, error = it.message) }
        }
    }

    fun playlist(id: String) {
        lastLoad = { playlist(id) }
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            music.playlist(id).onSuccess { p ->
                val meta = listOf("Playlist", "${p.trackCount} songs", p.subtitle.substringAfterLast("• ").takeIf { it.contains("min") || it.contains("hour") })
                    .filterNotNull().joinToString(" · ")
                _state.value = RemoteCollection(
                    header = CollectionHeader(p.title, p.author, meta, ArtworkUrls.sized(p.thumbnail.ifBlank { p.tracks.firstOrNull()?.thumbnail }, ArtworkUrls.Size.Hero)),
                    tracks = p.tracks, loading = false,
                )
            }.onFailure { _state.value = RemoteCollection(loading = false, error = it.message) }
        }
    }

    fun genre(name: String) {
        lastLoad = { genre(name) }
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            music.genre(name).onSuccess { tracks ->
                _state.value = RemoteCollection(
                    header = CollectionHeader(name, "", "${tracks.size} songs", tracks.firstOrNull()?.let { ArtworkUrls.sized(it.thumbnail, ArtworkUrls.Size.Hero) }),
                    tracks = tracks, loading = false,
                )
            }.onFailure { _state.value = RemoteCollection(loading = false, error = it.message) }
        }
    }

    fun rename(id: Long, name: String) = viewModelScope.launch { library.renamePlaylist(id, name) }
    fun setCover(id: Long, cover: String?) = viewModelScope.launch { library.setCover(id, cover) }
    fun delete(id: Long) = viewModelScope.launch { library.deletePlaylist(id) }
    fun clearHistory() = viewModelScope.launch { library.clearHistory() }
    fun removeAllDownloads() = viewModelScope.launch { downloads.removeAll() }
    fun pauseDownload(id: String) = viewModelScope.launch { downloads.pause(id) }
    fun resumeDownload(id: String) = viewModelScope.launch { downloads.resume(id) }
    fun cancelDownload(id: String) = viewModelScope.launch { downloads.remove(id) }
    fun pauseAllDownloads() = viewModelScope.launch { downloads.pauseAll() }
    fun resumeAllDownloads() = viewModelScope.launch { downloads.resumeAll() }
}

@Composable
fun AlbumScreen(id: String, vm: CollectionViewModel = hiltViewModel()) {
    LaunchedEffect(id) { vm.album(id) }
    val s by vm.state.collectAsState()
    val actions = LocalActions.current
    val header = s.header?.copy(onSubtitleClick = s.artistName?.let { n -> { actions.openArtist("", n.substringBefore(",").trim()) } })
    CollectionScaffold(header, s.tracks, s.loading, s.error, vm::retry, from = s.header?.title.orEmpty(), numbered = true, showArt = false)
}

@Composable
fun PlaylistScreen(id: String, vm: CollectionViewModel = hiltViewModel()) {
    LaunchedEffect(id) { vm.playlist(id) }
    val s by vm.state.collectAsState()
    CollectionScaffold(s.header, s.tracks, s.loading, s.error, vm::retry, from = s.header?.title.orEmpty())
}

@Composable
fun GenreScreen(name: String, vm: CollectionViewModel = hiltViewModel()) {
    LaunchedEffect(name) { vm.genre(name) }
    val s by vm.state.collectAsState()
    CollectionScaffold(s.header, s.tracks, s.loading, s.error, vm::retry, from = name)
}

@Composable
fun LikedScreen(vm: CollectionViewModel = hiltViewModel()) {
    val tracks by vm.library.liked.collectAsState(initial = null)
    val list = tracks.orEmpty()
    CollectionScaffold(
        CollectionHeader("Liked Songs", "", "${list.size} songs", glyph = { GlyphTile(Icons.Rounded.Favorite) }),
        list, loading = tracks == null, error = null, onRetry = {}, from = "Liked Songs",
        emptyTitle = "No liked songs yet", emptyMessage = "",
    )
}

@Composable
fun HistoryScreen(vm: CollectionViewModel = hiltViewModel()) {
    val tracks by vm.library.history.collectAsState(initial = null)
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    CollectionScaffold(
        CollectionHeader("Recently played", "", "${tracks.orEmpty().size} songs", glyph = { GlyphTile(Icons.Rounded.History) }),
        tracks.orEmpty(), loading = tracks == null, error = null, onRetry = {}, from = "Recently played",
        emptyTitle = "Nothing played yet", emptyMessage = "",
        onMore = { menu = true },
    )
    if (menu) GtSheet({ menu = false }) {
        Column(Modifier.navigationBarsPadding().padding(bottom = Space.md)) {
            MenuItem(Icons.Rounded.DeleteSweep, "Clear listening history") { menu = false; confirm = true }
        }
    }
    if (confirm) ConfirmDialog("Clear history?", "This removes your recently played list on this phone.", "Clear", { vm.clearHistory(); confirm = false }, { confirm = false })
}

@Composable
fun DownloadsScreen(vm: CollectionViewModel = hiltViewModel()) {
    val items by vm.downloads.items.collectAsState(initial = null)
    val done = items.orEmpty().filter { it.state == DownloadRepository.STATE_DONE }
    val pending = items.orEmpty().filter { it.state != DownloadRepository.STATE_DONE }
    val bytes by produceState(0L, done.size) { value = vm.downloads.storageBytes() }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val meta = buildString {
        append("${done.size} songs · ${formatBytes(bytes)}")
        if (pending.isNotEmpty()) append(" · ${pending.size} downloading")
    }
    CollectionScaffold(
        CollectionHeader("Downloads", "", meta, glyph = { GlyphTile(Icons.Rounded.Download) }),
        done.map { it.track }, loading = items == null, error = null, onRetry = {}, from = "Downloads",
        emptyTitle = if (pending.isEmpty()) "No downloads yet" else "", emptyMessage = "",
        onMore = if (done.isNotEmpty()) ({ menu = true }) else null,
        topContent = if (pending.isEmpty()) null else ({
            item(key = "downloading-header") {
                val anyActive = pending.any { it.state == DownloadRepository.STATE_RUNNING || it.state == DownloadRepository.STATE_QUEUED }
                Row(Modifier.fillMaxWidth().padding(start = Space.edge, end = Space.xs, top = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    Text("Downloading (${pending.size})", style = TypeScale.label, color = GT.TextSecondary, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton(onClick = { if (anyActive) vm.pauseAllDownloads() else vm.resumeAllDownloads() }) {
                        Text(if (anyActive) "Pause all" else "Resume all", color = GT.Accent)
                    }
                }
            }
            items(pending, key = { "dl-${it.track.id}" }) { d ->
                DownloadingRow(d, onPause = { vm.pauseDownload(d.track.id) }, onResume = { vm.resumeDownload(d.track.id) }, onCancel = { vm.cancelDownload(d.track.id) })
            }
            if (done.isNotEmpty()) item(key = "downloaded-header") {
                Text("Downloaded", style = TypeScale.label, color = GT.TextSecondary, modifier = Modifier.padding(start = Space.edge, top = Space.md, bottom = Space.xs))
            }
        }),
    )
    if (menu) GtSheet({ menu = false }) {
        Column(Modifier.navigationBarsPadding().padding(bottom = Space.md)) {
            MenuItem(Icons.Rounded.Delete, "Remove all downloads") { menu = false; confirm = true }
        }
    }
    if (confirm) ConfirmDialog("Remove all downloads?", "${done.size} songs (${formatBytes(bytes)}) will be deleted from this phone. You can download them again.", "Remove", { vm.removeAllDownloads(); confirm = false }, { confirm = false })
}

@Composable
fun UserPlaylistScreen(id: Long, vm: CollectionViewModel = hiltViewModel()) {
    val name by remember(id) { vm.library.playlistName(id) }.collectAsState(initial = null)
    val customCover by remember(id) { vm.library.playlistCover(id) }.collectAsState(initial = null)
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) scope.launch {
            val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.ghosttunes.mobile.ui.components.saveCoverImage(context, uri, id) }
            if (path != null) vm.setCover(id, path)
        }
    }
    val tracks by remember(id) { vm.library.playlistTracks(id) }.collectAsState(initial = null)
    val actions = LocalActions.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val list = tracks.orEmpty()
    val cover = customCover?.let { com.ghosttunes.mobile.ui.components.coverModel(it) } ?: list.firstOrNull()?.let { trackArtModel(it, ArtworkUrls.Size.Hero) }
    CollectionScaffold(
        name?.let { CollectionHeader(it, "Your playlist", "${list.size} songs", cover, glyph = if (cover == null) ({ GlyphTile(Icons.Rounded.Edit) }) else null) },
        list, loading = tracks == null, error = null, onRetry = {}, from = name.orEmpty(), playlistId = id,
        emptyTitle = "This playlist is empty", emptyMessage = "",
        onMore = { menu = true },
    )
    if (menu) GtSheet({ menu = false }) {
        Column(Modifier.navigationBarsPadding().padding(bottom = Space.md)) {
            MenuItem(Icons.Rounded.Image, "Change cover") {
                menu = false
                pickCover.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            if (customCover != null) MenuItem(Icons.Rounded.HideImage, "Remove cover") { menu = false; vm.setCover(id, null) }
            MenuItem(Icons.Rounded.Edit, "Rename") { menu = false; renaming = true }
            MenuItem(Icons.Rounded.Delete, "Delete playlist") { menu = false; deleting = true }
        }
    }
    if (renaming) NameDialog("Rename playlist", name.orEmpty(), "Save", { vm.rename(id, it); renaming = false }, { renaming = false })
    if (deleting) ConfirmDialog("Delete ${name.orEmpty()}?", "This playlist will be deleted from this phone.", "Delete", {
        vm.delete(id); deleting = false; actions.nav.popBackStack()
    }, { deleting = false })
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GT.Surface2,
        shape = RoundedCornerShape(Radii.sheet),
        title = { Text(title, style = TypeScale.title, color = GT.Text) },
        text = { Text(text, style = TypeScale.body, color = GT.TextSecondary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, style = TypeScale.label, color = GT.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = TypeScale.label, color = GT.TextSecondary) } },
    )
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / (1L shl 10).toDouble())
    else -> "$b B"
}


/** A song being downloaded: progress bar, how far, and Pause / Resume / Cancel. */
@Composable
private fun DownloadingRow(d: com.ghosttunes.mobile.download.DownloadItem, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    val paused = d.state == DownloadRepository.STATE_PAUSED
    val failed = d.state == DownloadRepository.STATE_FAILED
    val waiting = d.state == DownloadRepository.STATE_QUEUED && d.progress <= 0f
    val pct = (d.progress * 100).toInt().coerceIn(0, 100)
    val status = when {
        failed -> "Didn't finish · tap Resume to try again"
        paused -> "Paused · $pct%"
        waiting -> "Waiting…"
        else -> "$pct%" + if (d.bytes > 0) " · ${formatBytes(d.bytes)}" else ""
    }
    Row(Modifier.fillMaxWidth().padding(start = Space.edge, end = Space.xxs, top = Space.xs, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        com.ghosttunes.mobile.ui.components.Artwork(
            com.ghosttunes.mobile.ui.components.trackArtModel(d.track, ArtworkUrls.Size.Row), null, Modifier.size(Space.rowArt),
        )
        Spacer(Modifier.width(Space.sm))
        Column(Modifier.weight(1f)) {
            Text(d.track.title, style = TypeScale.bodyLarge, color = GT.Text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            if (waiting && !paused && !failed) {
                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = GT.Accent, trackColor = GT.Surface3)
            } else {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { d.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = if (paused || failed) GT.TextSecondary else GT.Accent, trackColor = GT.Surface3,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(status, style = TypeScale.caption, color = if (failed) GT.Accent else GT.TextSecondary, maxLines = 1)
        }
        if (paused || failed) {
            IconButton(onClick = onResume) { Icon(Icons.Rounded.PlayArrow, "Resume download of ${d.track.title}", tint = GT.Text) }
        } else {
            IconButton(onClick = onPause) { Icon(Icons.Rounded.Pause, "Pause download of ${d.track.title}", tint = GT.Text) }
        }
        IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel download of ${d.track.title}", tint = GT.TextSecondary) }
    }
}
