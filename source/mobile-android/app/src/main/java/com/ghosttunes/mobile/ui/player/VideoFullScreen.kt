package com.ghosttunes.mobile.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ClosedCaptionDisabled
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.playback.Progress
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.TypeScale
import kotlinx.coroutines.delay

/**
 * The music video full screen: edge to edge, turns with the phone, status bar hidden. Tap to show the
 * controls (they fade after a few seconds). The CC button lays the synced lyrics over the video like
 * subtitles (the current line big, the next one faint); tap again for just the video.
 */
@Composable
fun VideoFullScreen(
    track: Track,
    lyrics: LyricsUi,
    progress: Progress,
    playing: Boolean,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val activity = LocalContext.current as? Activity
    DisposableEffect(Unit) {
        val previous = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = previous
        }
    }
    var controls by remember { mutableStateOf(true) }
    var touches by remember { mutableIntStateOf(0) }
    var subtitles by rememberSaveable { mutableStateOf(true) }
    // Controls fade a few seconds after the last touch (they stay while paused).
    LaunchedEffect(controls, touches, playing) {
        if (controls && playing) { delay(3_500); controls = false }
    }
    val touch: () -> Unit = { touches++ }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controls = !controls; touch() },
    ) {
        VideoSurface(Modifier.fillMaxSize(), fit = true)

        if (subtitles && lyrics is LyricsUi.Synced) {
            LyricSubtitles(
                lyrics.lines, progress.positionMs,
                Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 104.dp else 28.dp, start = 24.dp, end = 24.dp),
            )
        }

        AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                // Top: title and close.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.FullscreenExit, "Exit full screen", tint = Color.White) }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(track.title, style = TypeScale.label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, style = TypeScale.caption, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (lyrics is LyricsUi.Synced) {
                        IconButton(onClick = { subtitles = !subtitles; touch() }) {
                            Icon(
                                if (subtitles) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionDisabled,
                                if (subtitles) "Hide lyrics on the video" else "Show lyrics on the video",
                                tint = if (subtitles) GT.Accent else Color.White,
                            )
                        }
                    }
                }
                // Middle: previous, play / pause, next.
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onPrevious(); touch() }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(36.dp)) }
                    IconButton(onClick = { onToggle(); touch() }, Modifier.size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(44.dp))
                    }
                    IconButton(onClick = { onNext(); touch() }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(36.dp)) }
                }
                // Bottom: progress.
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Scrubber(progress, onSeek = { onSeek(it); touch() })
                }
            }
        }
    }
}

/** The lyric being sung, big, with the next one faint underneath: subtitles over the video. */
@Composable
private fun LyricSubtitles(lines: List<LyricLine>, positionMs: Long, modifier: Modifier = Modifier) {
    val i = Lrc.activeIndex(lines, positionMs + 150)
    val current = lines.getOrNull(i)?.text.orEmpty()
    val next = lines.getOrNull(i + 1)?.text.orEmpty()
    val shadow = Shadow(Color.Black, blurRadius = 12f)
    AnimatedContent(current to next, modifier.widthIn(max = 720.dp), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "subtitle") { (now, after) ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (now.isNotBlank()) Text(
                now, color = Color.White, textAlign = TextAlign.Center,
                style = TypeScale.title.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold, shadow = shadow), maxLines = 3,
            )
            if (after.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(after, color = Color.White.copy(alpha = 0.55f), textAlign = TextAlign.Center, style = TypeScale.body.copy(shadow = shadow), maxLines = 2)
            }
        }
    }
}
