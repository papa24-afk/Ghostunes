package com.ghosttunes.mobile.playback

import android.content.Context
import android.os.SystemClock
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import com.ghosttunes.mobile.data.direct.DirectSource
import com.ghosttunes.mobile.data.direct.YouTubeStreamInterceptor
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.handoff.HandoffCoordinator
import com.ghosttunes.mobile.ui.player.MusicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Video mode (the Song / Video switch), kept alive outside the screen.
 *
 * Your choice stays until you change it (also after leaving the player or reopening the app). While it's
 * on and this phone is playing, you hear the song's official music video (so picture and sound always
 * match) and the song keeps time silently underneath, also with the player closed, the app in the
 * background or the screen off. The picture only downloads while it's on screen. The song's own sound
 * comes back whenever the video can't play (loading, a stall, no video, the video ended, Song chosen).
 */
@Singleton
class VideoMode @Inject constructor(
    private val context: Context,
    private val direct: DirectSource,
    okHttp: OkHttpClient,
    private val playback: PlaybackConnection,
    private val handoff: HandoffCoordinator,
    private val scope: CoroutineScope,
    private val aligner: SoundAligner,
) {
    enum class Status { Off, Loading, Ready, NoVideo }

    private val prefs = context.getSharedPreferences("video_mode", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("on", false))
    /** Your Song / Video choice. */
    val enabled: StateFlow<Boolean> = _enabled
    private val _status = MutableStateFlow(Status.Off)
    val status: StateFlow<Status> = _status

    /** YouTube only serves its stream links to requests made the way its own player makes them. */
    private val dataSource = OkHttpDataSource.Factory(
        okHttp.newBuilder().readTimeout(45, TimeUnit.SECONDS).addInterceptor(YouTubeStreamInterceptor()).build()
    )
    private var player: ExoPlayer? = null
    private var playerFor: String? = null
    private var job: Job? = null
    private var surface: TextureView? = null
    private var hasSound = false

    init {
        scope.launch(Dispatchers.Main) {
            combine(
                _enabled,
                playback.state.map { it.current }.distinctUntilChanged { a, b -> a?.id == b?.id },
                handoff.remote.map { it != null }.distinctUntilChanged(),
            ) { on, track, remote -> Triple(on, track, remote) }
                .collect { (on, track, remote) -> update(on, track, remote) }
        }
        // Play / pause with the song.
        scope.launch(Dispatchers.Main) {
            playback.state.map { it.playWhenReady }.distinctUntilChanged().collect { player?.playWhenReady = it }
        }
    }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("on", on).apply()
        _enabled.value = on
    }

    /** Show the picture here (the player screen); the picture downloads only while shown. */
    /** Places showing the picture (the player screen, full screen on top): the newest one shows it. */
    private val surfaces = ArrayList<TextureView>()

    fun attach(view: TextureView) {
        surfaces.remove(view)
        surfaces += view
        surface = view
        player?.let { it.setVideoTextureView(view); showPicture(it, true) }
    }

    fun detach(view: TextureView) {
        val wasShowing = surfaces.lastOrNull() === view
        surfaces.remove(view)
        if (!wasShowing) return
        player?.clearVideoTextureView(view)
        val back = surfaces.lastOrNull()
        surface = back
        // Leaving full screen hands the picture back to the player screen; no screen left: sound only.
        player?.let { p -> if (back != null) p.setVideoTextureView(back) else showPicture(p, false) }
    }

    private fun showPicture(p: ExoPlayer, on: Boolean) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build()
    }

    private fun update(on: Boolean, track: Track?, remote: Boolean) {
        // While the PC plays, the PC has the sound; the player screen shows a silent video then.
        if (!on || track == null || remote || !Regex("""^[\w-]{11}$""").matches(track.id)) { stop(); _status.value = Status.Off; return }
        if (playerFor == track.id) return
        start(track)
    }

    private fun songSound(on: Boolean) = playback.setSongSound(on)

    private fun releaseSound() {
        if (hasSound) { hasSound = false; songSound(true) }
        player?.volume = 0f
    }

    private fun stop() {
        job?.cancel(); job = null
        releaseSound()
        player?.let { p -> surface?.let(p::clearVideoTextureView); p.release() }
        player = null
        playerFor = null
    }

    private fun start(track: Track) {
        stop()
        playerFor = track.id
        _status.value = Status.Loading
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 90_000, 1_500, 3_000).build())
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep streaming with the screen off
            .build()
            .apply { volume = 0f; repeatMode = Player.REPEAT_MODE_OFF }
        player = p
        surface?.let(p::setVideoTextureView)
        showPicture(p, surface != null)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { releaseSound(); _status.value = Status.NoVideo }
            override fun onRenderedFirstFrame() { _status.value = Status.Ready }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) releaseSound() // the video finished before the song
                if (state == Player.STATE_READY && surface == null && _status.value == Status.Loading) _status.value = Status.Ready
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Never silence: while the video stalls to load, the song's own sound fills in.
                if (hasSound) songSound(!isPlaying && playback.state.value.playWhenReady)
            }
        })

        job = scope.launch(Dispatchers.Main) {
            val title = track.title
            val artist = track.artist
            data class Src(val vid: String, val video: String, val audio: String?)
            val src = withContext(Dispatchers.IO) {
                val musicVideo = runCatching { direct.musicVideoId(title, artist) }.getOrNull()
                listOfNotNull(musicVideo, track.id).distinct().firstNotNullOfOrNull { vid ->
                    val video = runCatching { direct.videoStream(vid) }.getOrNull() ?: return@firstNotNullOfOrNull null
                    Src(vid, video, runCatching { direct.stream(vid).url }.getOrNull())
                }
            }
            if (src == null || player !== p) { if (player === p) _status.value = Status.NoVideo; return@launch }
            // Where the song sits in this video, measured from the sound (the song's own video: no offset).
            syncMap = null
            if (src.vid != track.id) launch(Dispatchers.IO) {
                val m = runCatching { aligner.map(track.id, src.vid) }.getOrNull()
                if (player === p && m != null) syncMap = m
            }
            sameVideo = src.vid == track.id
            val factory = DefaultMediaSourceFactory(dataSource)
            val video = factory.createMediaSource(MediaItem.fromUri(src.video))
            val source = src.audio?.let { MergingMediaSource(true, video, factory.createMediaSource(MediaItem.fromUri(it))) } ?: video
            p.setMediaSource(source, playback.progress.value.positionMs)
            p.prepare()
            p.playWhenReady = playback.state.value.playWhenReady
            syncLoop(p, withSound = src.audio != null)
        }
    }

    /** Where each part of the song is in the video, measured from the sound (null until known). */
    @Volatile private var syncMap: AudioAlign.SyncMap? = null
    /** The video is the song's own upload: no offset. */
    @Volatile private var sameVideo = false

    /**
     * Keeping things in step. Before the video's sound takes over, the video is lined up with the song.
     * After that the video leads (you hear it) and is never pulled around (that looked like jumping); the
     * silent song follows it instead, so the lyrics and progress bar match what you hear. The video only
     * moves when you move the song yourself (scrub, skip within the song).
     */
    private suspend fun syncLoop(p: ExoPlayer, withSound: Boolean) {
        val clock = MusicClock()
        var lastSong = -1L
        var lined = false
        var ignoreMovesUntil = 0L // our own small moves of the song aren't you scrubbing
        var appliedOffset: Long? = null
        while (player === p) {
            delay(250)
            val now = SystemClock.elapsedRealtime()
            val playing = playback.state.value.playWhenReady
            val songPos = playback.progress.value.positionMs
            clock.report(songPos, now, playing)
            // Did you move the song? Its position leapt more than 2 s between two checks 0.25 s apart
            // (playing never does that; a song stalling to load just stands still).
            val songMoved = now > ignoreMovesUntil && lastSong >= 0 && kotlin.math.abs(songPos - lastSong) > 2_000
            lastSong = songPos
            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) continue
            val map = syncMap
            val offset = when { sameVideo -> 0L; map != null -> map.offsetAt(songPos); else -> guessOffset(p) }
            if (!lined || songMoved) {
                if (p.playbackState == Player.STATE_BUFFERING && lined) continue
                if (p.duration > 0 || songMoved) {
                    val target = (clock.estimate(now, playing) + offset).coerceAtLeast(0)
                    if (kotlin.math.abs(p.currentPosition - target) > 1_500) p.seekTo(target)
                    lined = true
                }
                continue
            }
            if (!playing) continue
            // Playing and lined up: the video's sound takes over from the song.
            if (withSound && !hasSound && p.isPlaying && p.audioFormat != null) {
                p.volume = 1f
                hasSound = true
                songSound(false)
            }
            // The silent song follows what you hear (lyrics, progress), at the measured offset once known.
            if (hasSound && p.isPlaying && now > ignoreMovesUntil) {
                // With the map, an intro or skit in the video (not in the song) just lets the song wait.
                val songShould = if (map != null) map.songAt(p.currentPosition) ?: -1L else p.currentPosition - offset
                val drift = kotlin.math.abs(songPos - songShould)
                val offsetChanged = appliedOffset != offset
                if (songShould >= 0 && (drift > 400 || (offsetChanged && drift > 150))) {
                    playback.seekTo(songShould)
                    ignoreMovesUntil = now + 1_500
                    lastSong = -1
                }
                appliedOffset = offset
            }
        }
    }

    /** Before it's measured: music videos often run longer than the song (an intro). */
    private fun guessOffset(p: ExoPlayer): Long {
        val songMs = playback.progress.value.durationMs
        val extra = p.duration.takeIf { it > 0 && songMs > 0 }?.let { it - songMs } ?: return 0
        return if (extra in 0L..30_000L) extra else 0L
    }
}
