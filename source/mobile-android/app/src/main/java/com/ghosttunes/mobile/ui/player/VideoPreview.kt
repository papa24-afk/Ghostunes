package com.ghosttunes.mobile.ui.player

import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.ghosttunes.mobile.data.direct.DirectSource
import com.ghosttunes.mobile.data.direct.YouTubeStreamInterceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.TypeScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject
import android.os.SystemClock

@HiltViewModel
class VideoPreviewViewModel @Inject constructor(private val direct: DirectSource, okHttp: OkHttpClient) : ViewModel() {
    /** YouTube only serves its stream links to requests made the way its own player makes them. */
    val dataSource = OkHttpDataSource.Factory(
        okHttp.newBuilder().readTimeout(45, TimeUnit.SECONDS).addInterceptor(YouTubeStreamInterceptor()).build()
    )

    data class Sources(val video: String, val audio: String?)

    /**
     * The song's real music video when there is one (not the cover-only "art track"), else its own video;
     * with that video's own sound when [withSound].
     */
    suspend fun sources(id: String, title: String, artist: String, withSound: Boolean): Sources? = withContext(Dispatchers.IO) {
        val musicVideo = runCatching { direct.musicVideoId(title, artist) }.getOrNull()
        for (vid in listOfNotNull(musicVideo, id).distinct()) {
            val video = runCatching { direct.videoStream(vid) }.getOrNull() ?: continue
            val audio = if (withSound) runCatching { direct.stream(vid).url }.getOrNull() else null
            return@withContext Sources(video, audio)
        }
        null
    }
}

/** The screen's handle on [VideoMode] (which keeps running when the screen closes). */
@HiltViewModel
class VideoModeViewModel @Inject constructor(val mode: com.ghosttunes.mobile.playback.VideoMode) : ViewModel()

/** The picture of the running music video (Video mode on this phone); attaches while on screen. */
@Composable
fun VideoSurface(modifier: Modifier = Modifier, fit: Boolean = false, vm: VideoModeViewModel = hiltViewModel()) {
    val status by vm.mode.status.collectAsState()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        var view by remember { mutableStateOf<TextureView?>(null) }
        // Full screen: as big as fits (sideways fills the height); otherwise the width.
        val wide = fit && maxWidth / maxHeight > 16f / 9f
        AndroidView(
            factory = { TextureView(it).also { v -> view = v; vm.mode.attach(v) } },
            modifier = if (wide) Modifier.fillMaxHeight().aspectRatio(16f / 9f) else Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        )
        DisposableEffect(Unit) { onDispose { view?.let(vm.mode::detach) } }
        when (status) {
            com.ghosttunes.mobile.playback.VideoMode.Status.Loading, com.ghosttunes.mobile.playback.VideoMode.Status.Off ->
                CircularProgressIndicator(color = GT.Text, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            com.ghosttunes.mobile.playback.VideoMode.Status.NoVideo ->
                Text("No video for this song", style = TypeScale.label, color = GT.TextSecondary, textAlign = TextAlign.Center)
            else -> Unit
        }
    }
}

/** Only YouTube songs have a video. */
fun hasVideo(id: String) = Regex("""^[\w-]{11}$""").matches(id)

/** "Song | Video" switch, like YouTube Music's. */
@Composable
fun SongVideoSwitch(video: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f)).padding(3.dp)) {
        for ((label, isVideo) in listOf("Song" to false, "Video" to true)) {
            val selected = video == isVideo
            Text(
                label,
                style = TypeScale.label,
                color = if (selected) Color.Black else GT.Text,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) Color.White else Color.Transparent)
                    .clickable { onChange(isVideo) }
                    .padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * The song's video, muted, kept in step with the music (which keeps playing as normal, here or on the
 * PC). [positionMs] is read often; [playing] follows the music.
 */
@Composable
fun VideoPreview(
    trackId: String, title: String, artist: String,
    positionMs: () -> Long, songDurationMs: () -> Long, playing: Boolean,
    modifier: Modifier = Modifier,
    /** Play the music video's own sound (the song keeps time silently); false while the PC plays. */
    withSound: Boolean = false,
    /** Called with true once the video's sound has taken over, false when the song's sound should return. */
    onSoundTaken: (Boolean) -> Unit = {},
    vm: VideoPreviewViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var state by remember { mutableStateOf("loading") } // loading | ready | none
    val player = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(vm.dataSource))
            // Keep plenty loaded ahead so short network slowdowns don't freeze the picture.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 90_000, 1_500, 3_000)
                    .build()
            )
            .build().apply { volume = 0f; repeatMode = Player.REPEAT_MODE_OFF }
    }
    val position by rememberUpdatedState(positionMs)
    val songDuration by rememberUpdatedState(songDurationMs)
    val playingNow by rememberUpdatedState(playing)
    val soundTaken by rememberUpdatedState(onSoundTaken)
    var hasSound by remember { mutableStateOf(false) }

    /** Where the video should be: the song's position, shifted by an intro; null when they don't line up. */
    fun offsetMs(): Long? {
        val extra = player.duration.takeIf { it > 0 && songDuration() > 0 }?.let { it - songDuration() } ?: return null
        return if (extra in -3_000L..30_000L) extra.coerceAtLeast(0) else null
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                state = "none"
                if (hasSound) { hasSound = false; player.volume = 0f; soundTaken(false) }
            }
            override fun onRenderedFirstFrame() {
                state = "ready"
                // The picture is up: line it up with the song once more, then switch to the video's sound.
                if (withSound && !hasSound && player.audioFormat != null) {
                    player.seekTo(position() + (offsetMs() ?: 0))
                    player.volume = 1f
                    hasSound = true
                    soundTaken(true)
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                // The video finished before the song: the song's own sound comes back.
                if (playbackState == Player.STATE_ENDED && hasSound) { hasSound = false; player.volume = 0f; soundTaken(false) }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Never silence: while the video stalls to load (a skip, slow Wi-Fi) the song's own sound
                // fills in, and hands back as soon as the video moves again.
                if (hasSound) soundTaken(isPlaying || !playingNow)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            if (hasSound) soundTaken(false)
            player.release()
        }
    }

    LaunchedEffect(trackId, withSound) {
        state = "loading"
        if (hasSound) { hasSound = false; player.volume = 0f; soundTaken(false) }
        val src = vm.sources(trackId, title, artist, withSound)
        if (src == null) { state = "none"; return@LaunchedEffect }
        val factory = DefaultMediaSourceFactory(vm.dataSource)
        val video = factory.createMediaSource(MediaItem.fromUri(src.video))
        val source = if (src.audio != null) MergingMediaSource(true, video, factory.createMediaSource(MediaItem.fromUri(src.audio))) else video
        player.setMediaSource(source, position())
        player.prepare()
        player.playWhenReady = playingNow
    }
    LaunchedEffect(playing) { player.playWhenReady = playing }

    // Stay in step without stutter: small drift is fixed by playing a touch faster or slower; only big
    // gaps (a skip, a slow start) jump, and rarely (see VideoSync). With the video's sound on, speed is
    // never changed (it would be heard): the video leads, and only a skip in the song moves it.
    LaunchedEffect(trackId, withSound) {
        val clock = MusicClock()
        val sync = VideoSync(nudge = !withSound)
        while (true) {
            delay(250)
            val now = SystemClock.elapsedRealtime()
            clock.report(position(), now, playingNow)
            if (!playingNow || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) continue
            val offset = offsetMs()
            if (offset == null) {
                // Video and song are very different (skits, a long story): let the video play along.
                if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
                continue
            }
            val target = clock.estimate(now, true) + offset
            when (val action = sync.step(player.currentPosition, target, player.playbackState == Player.STATE_BUFFERING, now)) {
                is VideoSync.Action.Seek -> player.seekTo(action.toMs)
                is VideoSync.Action.Speed -> player.setPlaybackSpeed(action.speed)
                VideoSync.Action.None -> Unit
            }
        }
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { TextureView(it).also(player::setVideoTextureView) },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        )
        when (state) {
            "loading" -> CircularProgressIndicator(color = GT.Text, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            "none" -> Text("No video for this song", style = TypeScale.label, color = GT.TextSecondary, textAlign = TextAlign.Center)
        }
    }
}
